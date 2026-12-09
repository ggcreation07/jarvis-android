package app.shilex.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SupportTest {
    @Test
    fun upiLinkHasNoAmountAndIsEncoded() {
        assertEquals(
            "upi://pay?pa=dev%40okaxis&pn=Test%20Name&cu=INR&tn=Support%20Love%20Hacker",
            Support.upiLink(" dev@okaxis ", "Test Name"),
        )
    }
}
