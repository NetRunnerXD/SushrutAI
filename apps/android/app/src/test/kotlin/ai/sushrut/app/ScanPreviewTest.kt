package ai.sushrut.app

import ai.sushrut.ai.Medicine
import ai.sushrut.ai.MedicinePrice
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.app.ui.scan.LabReview
import ai.sushrut.app.ui.scan.PrescriptionReview
import ai.sushrut.app.ui.scan.PriceState
import ai.sushrut.data.HealthRecord
import ai.sushrut.data.LabReading
import ai.sushrut.data.LabValue
import ai.sushrut.data.PrescriptionReading
import ai.sushrut.data.RxMedicine
import ai.sushrut.designsystem.AppPalette
import ai.sushrut.designsystem.SushrutTheme
import ai.sushrut.designsystem.ThemeMode
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the prescription and lab-report screens as read from a photo (with prices, times of day and lab panels)
 * on a tall phone, so a whole reading fits one picture. Runs only when PREVIEW_OUT is set:
 *   PREVIEW_OUT=/path ./gradlew :app:testDebugUnitTest --tests '*ScanPreviewTest*'
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h2300dp-420dpi")
class ScanPreviewTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val out: File? = System.getenv("PREVIEW_OUT")?.let { File(it).apply { mkdirs() } }

    private fun shot(name: String, content: @Composable () -> Unit) {
        rule.setContent { SushrutTheme(mode = ThemeMode.LIGHT, palette = AppPalette.ORIGINAL) { content() } }
        rule.mainClock.advanceTimeBy(2000)
        rule.waitForIdle()
        val v = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        File(out, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun med(id: String, name: String, composition: String, perUnit: Double, mrp: Double, ja: Boolean = false) =
        Medicine(id, name, if (ja) "PMBI" else "Maker", composition, "Tablet", "Strip of 10 tablets", mrp, perUnit, ja, "sample")

    private val rx = PrescriptionReading(
        doctor = "Dr. A. Sharma", date = "12 Dec 2026",
        medicines = listOf(
            RxMedicine("Glycomet", "500 mg", frequency = "1-0-1", timing = "after food", durationDays = 30,
                matchBand = "accept", matchedName = "Glycomet 500 Tablet", productId = "m1", salts = "Metformin 500 mg"),
            RxMedicine("Pan", "40 mg", frequency = "OD", timing = "before breakfast", durationDays = 30,
                matchBand = "accept", matchedName = "Pan 40 Tablet", productId = "p1", salts = "Pantoprazole 40 mg"),
            RxMedicine("Atorva", "10 mg", frequency = "HS", durationDays = 30,
                matchBand = "confirm", choices = listOf("Atorva 10 Tablet", "Atorvas 10 Tablet"), choiceIds = listOf("a1", "a2"),
                choiceSalts = listOf("Atorvastatin 10 mg", "Atorvastatin 10 mg"), unsure = true),
        ),
        advice = listOf("Walk 30 minutes a day"),
    )

    private val prices = mapOf(
        "m1" to PriceState.Found(MedicinePrice(med("m1", "Glycomet 500 Tablet", "Metformin (500mg)", 2.05, 20.5),
            med("j1", "Metformin 500 mg (Jan Aushadhi)", "Metformin (500mg)", 0.42, 4.2, ja = true))),
        "p1" to PriceState.Found(MedicinePrice(med("p1", "Pan 40 Tablet", "Pantoprazole (40mg)", 15.6, 156.0),
            med("j2", "Pantoprazole 40 mg (Jan Aushadhi)", "Pantoprazole (40mg)", 1.1, 11.0, ja = true))),
    )

    @Config(qualifiers = "w411dp-h3400dp-420dpi")
    @Test fun prescription() {
        assumeTrue(out != null)
        val record = HealthRecord("prescription", "server", prescription = rx)
        shot("rx-review.png") {
            ScreenScaffold("Read a prescription or report", {}) {
                PrescriptionReview(record, rx, emptyList(), null, prices, false, {}, {}, { _, _, _ -> }, {})
            }
        }
    }

    @Test fun prescriptionSaved() {
        assumeTrue(out != null)
        val saved = rx.copy(medicines = rx.medicines.take(2))
        val record = HealthRecord("prescription", "server", prescription = saved)
        shot("rx-saved.png") {
            ScreenScaffold("Read a prescription or report", {}) {
                PrescriptionReview(record, saved, emptyList(), 1L, prices, false, {}, {}, { _, _, _ -> }, {})
            }
        }
    }

    @Test fun labReport() {
        assumeTrue(out != null)
        val lab = LabReading("City Diagnostics", "10 Dec 2026", listOf(
            LabValue("Haemoglobin", "11.2", "g/dL", 13.0, 17.0),
            LabValue("Total WBC count", "7800", "/cumm", 4000.0, 11000.0),
            LabValue("Platelet count", "2.4", "lakh/cumm", 1.5, 4.5),
            LabValue("Fasting blood sugar", "142", "mg/dL", 70.0, 100.0),
            LabValue("HbA1c", "7.4", "%", 4.0, 5.6),
            LabValue("Serum creatinine", "1.0", "mg/dL", 0.7, 1.3),
            LabValue("Potassium", "45", "mmol/L", 3.5, 5.1, check = "implausible"),
            LabValue("LDL cholesterol", "162", "mg/dL", null, 100.0, "< 100"),
            LabValue("Triglycerides", "320", "mg/dL", null, 150.0, "< 150"),
            LabValue("HDL cholesterol", "44", "mg/dL", 40.0, 60.0),
            LabValue("TSH", "2.1", "µIU/mL", 0.4, 4.0),
        ))
        val record = HealthRecord("lab", "server", lab = lab)
        shot("lab-review.png") {
            ScreenScaffold("Read a prescription or report", {}) {
                LabReview(record, lab, null, {}, {})
            }
        }
    }
}
