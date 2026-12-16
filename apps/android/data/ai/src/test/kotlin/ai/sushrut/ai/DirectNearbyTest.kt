package ai.sushrut.ai

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectNearbyTest {
    private val busy = MockWebServer()
    private val map = MockWebServer()

    @After fun done() { busy.shutdown(); map.shutdown() }

    private val overpass = """{"elements":[
        {"type":"node","lat":22.60,"lon":88.40,"tags":{"amenity":"hospital","name":"Far Hospital","phone":"033 2345 6789"}},
        {"type":"node","lat":22.571,"lon":88.361,"tags":{"amenity":"hospital","name":"Near Hospital","phone":"2345 6789"}},
        {"type":"node","lat":22.58,"lon":88.37,"tags":{"emergency":"ambulance_station","phone":"+91 98300 12345"}}]}"""

    @Test fun `asks the next map server when one is busy, rounds the location, picks a dialable place`() = runTest {
        repeat(3) { busy.enqueue(MockResponse().setResponseCode(429)) }
        repeat(3) { map.enqueue(MockResponse().setBody(overpass)) }
        val r = DirectNearby(OkHttpClient(), listOf(busy.url("/i").toString(), map.url("/i").toString())).find(22.5726, 88.3639)
        val n = (r as ServerResult.Ok).value
        val sent = map.takeRequest().body.readUtf8()
        assertTrue(sent, sent.contains("22.57%2C88.36"))         // ~1 km, not the GPS fix
        assertFalse(sent.contains("22.5726"))
        // the nearer hospital's number has no area code, so the button goes to the ambulance station
        assertEquals("Ambulance station", n.best!!.name)
        assertEquals("+919830012345", n.best!!.dial)
        assertNull(n.places.first { it.name == "Near Hospital" }.dial)
    }

    @Test fun `no map server reachable is a failure, not an empty list`() = runTest {
        busy.enqueue(MockResponse().setResponseCode(503))
        val r = DirectNearby(OkHttpClient(), listOf(busy.url("/i").toString())).find(22.57, 88.36)
        assertTrue(r is ServerResult.Failed)
    }

    @Test fun `the kept list reads back the same, with when it was saved`() {
        val n = ServerParsing.nearby(ai.sushrut.clinical.NearbyHelp.let {
            kotlinx.serialization.json.Json.parseToJsonElement("""{"places":[{"name":"A","kind":"ambulance","phone":"108","dial":"108","lat":1,"lon":2,
              "distance_km":0.4},{"name":"B","kind":"hospital","phone":"+91 33 2345 6789","dial":"+913323456789","lat":1,"lon":2,"distance_km":2.0,
              "checked":true}],"best":{"name":"B","kind":"hospital","phone":"+91 33 2345 6789","dial":"+913323456789","lat":1,"lon":2,
              "distance_km":2.0,"checked":true},"unavailable":false,"note":"x"}""") as kotlinx.serialization.json.JsonObject
        })
        val back = NearbyCodec.decode(NearbyCodec.encode(n.copy(savedAt = 42L)))
        assertEquals(n.copy(savedAt = 42L), back)
        val none = NearbyCodec.decode(NearbyCodec.encode(n.copy(best = null)))
        assertNull(none.best)                                   // "no button" stays no button
    }
}
