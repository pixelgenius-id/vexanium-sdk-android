package com.vexanium.sdk

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VexaniumApiTest {
    private fun api(status: Int, body: String): VexaniumApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("test")
                .body(body.toResponseBody())
                .build()
        }.build()
        return VexaniumApi("https://rpc.invalid", client)
    }

    @Test fun failedBalanceIsNotAnEmptyBalance() {
        val error = assertThrows(VexaniumException::class.java) {
            api(503, "[]").getCurrencyBalance("vex.token", "alice")
        }
        assertTrue(error.message.orEmpty().contains("503"))
    }

    @Test fun successfulEmptyBalanceIsValid() {
        assertEquals(emptyList<String>(), api(200, "[]").getCurrencyBalance("vex.token", "alice"))
    }

    @Test fun successfulBalanceIsPreserved() {
        val balances = api(200, """["1.0000 VEX"]""").getCurrencyBalance("vex.token", "alice")
        assertEquals(listOf("1.0000 VEX"), balances)
    }

    @Test fun failedPostCannotReturnATransactionId() {
        assertThrows(VexaniumException::class.java) {
            api(502, """{"transaction_id":"unexpected"}""").pushTransaction("00", emptyList())
        }
    }

    @Test fun failedGetCannotReturnAnObject() {
        assertThrows(VexaniumException::class.java) {
            api(403, """{"account_name":"alice"}""").get("/custom")
        }
    }

    @Test fun rpcDetailsSurviveHttpErrors() {
        val body = """{"error":{"what":"failed","details":[{"message":"unknown account"}]}}"""
        val error = assertThrows(VexaniumException::class.java) {
            api(500, body).post("/custom", JSONObject())
        }
        assertEquals("unknown account", error.message)
    }

    @Test fun embeddedRpcErrorIsRejectedEvenOnSuccess() {
        val error = assertThrows(VexaniumException::class.java) {
            api(200, """{"error":{"what":"failed"}}""").post("/custom", JSONObject())
        }
        assertEquals("failed", error.message)
    }

    @Test fun nonJsonErrorReportsStatusWithoutEchoingBody() {
        val error = assertThrows(VexaniumException::class.java) {
            api(502, "<html>gateway details</html>").post("/custom", JSONObject())
        }
        assertTrue(error.message.orEmpty().contains("502"))
        assertTrue("gateway details" !in error.message.orEmpty())
    }

    private fun wallet(body: String) = VexaniumWallet(
        "alice",
        VexaniumKey(ByteArray(32) { 1 }),
        api(200, body),
        VexaniumHyperion("https://history.invalid"),
    )

    @Test fun emptyBalanceIsStillZero() = runBlocking {
        assertEquals(VexBalance("alice", 0.0, "VEX"), wallet("[]").getBalance())
    }

    @Test fun malformedAssetCannotBecomeZero() {
        for (asset in listOf("invalid VEX", "NaN VEX", "Infinity VEX", "1.0000", "1.0000 XYZ")) {
            assertThrows(VexaniumException::class.java) {
                runBlocking { wallet("""["$asset"]""").getBalance() }
            }
        }
    }

    @Test fun filteredBalanceRejectsAmbiguousRows() {
        assertThrows(VexaniumException::class.java) {
            runBlocking { wallet("""["1.0000 VEX","2.0000 VEX"]""").getBalance() }
        }
    }

    @Test fun invalidRowFailsTheBalanceList() {
        assertThrows(VexaniumException::class.java) {
            runBlocking { wallet("""["1.0000 VEX","invalid XYZ"]""").getAllBalances() }
        }
    }

    @Test fun balancesPreserveSymbolsAndVariablePrecision() = runBlocking {
        val balances = wallet("""["1.1250 VEX","3 XYZ","0.123456 TOKEN"]""").getAllBalances()
        assertEquals(
            listOf(VexBalance("alice", 1.125, "VEX"), VexBalance("alice", 3.0, "XYZ"),
                VexBalance("alice", 0.123456, "TOKEN")),
            balances,
        )
    }

    @Test fun assetStringsUseDecimalPointsWithIndonesianLocale() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("id-ID"))
            assertEquals("1.5000 VEX", VexaniumWallet.formatQuantity(1.5))
            assertEquals("1.250000 XYZ", VexToken("XYZ", 1.25, 6, "xyz.token").asAsset())
            assertEquals("1 VEX", VexBalance("alice", 1.0, "VEX").toString())
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }
}
