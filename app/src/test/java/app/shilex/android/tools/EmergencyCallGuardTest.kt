package app.shilex.android.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergencyCallGuardTest {
    @Test
    fun blocksEmergencyAndSensitiveNumbers() {
        listOf(
            "100", "101", "102", "104", "108", "112", "181",
            "1090", "1091", "1098", "1930", "155260",
            "911", "999", "000", "0100", "+91 100", "+91-112", "0091108",
        ).forEach { number ->
            assertTrue("Expected blocked number: $number", EmergencyCallGuard.isBlockedNumber(number))
            assertTrue("Expected blocked text for number: $number", EmergencyCallGuard.isBlockedText("", number))
        }
    }

    @Test
    fun blocksEmergencyAndSensitiveServiceNames() {
        listOf(
            "Police",
            "police station",
            "Ambulance",
            "fire brigade",
            "Emergency",
            "emargency",
            "women helpline",
            "child helpline",
            "cyber crime",
            "traffic police",
            "thana",
            "SOS",
            "call 100",
        ).forEach { name ->
            assertTrue("Expected blocked name: $name", EmergencyCallGuard.isBlockedName(name))
            assertTrue("Expected blocked text for name: $name", EmergencyCallGuard.isBlockedText(name, ""))
        }
    }

    @Test
    fun allowsNormalContactsAndRegularMobileNumbers() {
        listOf(
            "Rahul" to "+919876543210",
            "Mummy" to "9876543210",
            "Papa" to "+911001234567",
            "Amit" to "1123456789",
            "Copeland" to "9112345678",
            "Dr. Sharma" to "+919988776655",
            "Office Reception" to "02226543210",
        ).forEach { (name, number) ->
            assertFalse("Unexpectedly blocked: $name / $number", EmergencyCallGuard.isBlockedText(name, number))
        }
    }
}
