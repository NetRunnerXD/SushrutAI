package ai.sushrut.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerParsingTest {
    private fun o(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test fun `search results`() {
        val r = ServerParsing.search(o("""{"query":"dolo","results":[
            {"id":"p1","name":"Dolo 650","manufacturer":"Micro Labs","composition":[{"generic":"paracetamol","strength":650.0,"unit":"mg","per":null}],
             "form":"TAB","pack_size":15.0,"pack_unit":"units","is_janaushadhi":false,
             "price":{"mrp_inr":33.5,"per_unit_inr":2.23,"source":"NPPA"},"match_score":0.9},
            {"id":"p2","name":"Paracetamol 650 (JA)","manufacturer":"BPPI","composition":"Paracetamol 650 mg","form":"tablet",
             "is_janaushadhi":true,"price":null}]}"""))
        assertEquals("Paracetamol 650 mg", r[0].composition)
        assertEquals("tablet", r[0].form)
        assertEquals("15 tablets", r[0].pack)
        assertEquals(2.23, r[0].perUnit!!, 0.0)
        assertTrue(r[1].janAushadhi); assertNull(r[1].mrp)
    }

    @Test fun `alternatives cheapest first with warnings`() {
        val a = ServerParsing.alternatives(o("""{"product":{"id":"p1","name":"A"},"alternatives":[
            {"id":"x","name":"Pricey","price":{"per_unit_inr":5.0}},{"id":"y","name":"NoPrice"},{"id":"z","name":"Cheap","price":{"per_unit_inr":1.1}}],
            "janaushadhi":[],"nti":["warfarin"],"banned_fdc":[{"description":"Nimesulide + Paracetamol for children","status":"in force"}],
            "warnings":["Do not switch narrow-therapeutic-index medicines without your doctor"]}"""))
        assertEquals(listOf("Cheap", "Pricey", "NoPrice"), a.alternatives.map { it.name })
        assertEquals(2, a.warnings.size)
        assertEquals(listOf("warfarin"), a.narrowTherapeutic)
    }

    @Test fun `nearby places`() {
        val n = ServerParsing.nearby(o("""{"places":[{"name":"City Hospital","kind":"hospital","phone":"+913322","lat":22.5,"lon":88.3,
            "distance_km":1.2,"emergency_dept":true,"address":null,"source":"openstreetmap"},{"name":"","kind":"clinic"}],
            "national":[],"unavailable":false,"note":"From OpenStreetMap"}"""))
        assertEquals(1, n.places.size)
        assertTrue(n.places[0].emergencyDept); assertNull(n.places[0].address)
    }
}
