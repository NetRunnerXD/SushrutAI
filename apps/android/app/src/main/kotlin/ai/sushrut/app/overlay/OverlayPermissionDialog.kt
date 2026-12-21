package ai.sushrut.app.overlay

import ai.sushrut.app.R
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Opens Android's "Display over other apps" settings screen for Sushrut AI (called only on user tap). */
fun openOverlayPermissionSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/**
 * In-app explanation dialog shown before sending the user to Android's "Display over other apps" screen.
 */
@Composable
fun OverlayPermissionDialog(
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Sushrut.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surfaceRaised,
        title = {
            Text(
                text = stringResource(R.string.overlay_perm_title),
                style = Sushrut.type.titleLarge,
                color = c.text,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.overlay_perm_body),
                style = Sushrut.type.bodyMedium,
                color = c.textMuted,
            )
        },
        confirmButton = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                SushrutButton(
                    text = stringResource(R.string.overlay_perm_action),
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth(),
                    tone = ButtonTone.PRIMARY,
                )
                SushrutButton(
                    text = stringResource(R.string.overlay_not_now),
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    tone = ButtonTone.SECONDARY,
                )
            }
        },
    )
}
