package com.musa.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Emulator safe mode: detection must never fire on a real phone
 *  or under Robolectric, and an explicit extra always wins. */
class EmulatorSafeModeTest {

    private val honor = EmulatorSafeMode.Signals(
        fingerprint = "HONOR/VKP-NX9/HNVKP:16/HONORVKP-NX9/user/release-keys",
        model = "VKP-NX9",
        manufacturer = "HONOR",
        brand = "HONOR",
        device = "HNVKP",
        product = "VKP-NX9",
        hardware = "qcom",
    )

    private val ciEmulator = EmulatorSafeMode.Signals(
        fingerprint = "google/sdk_gphone64_x86_64/emu64xa:14/UE1A/user/release-keys",
        model = "sdk_gphone64_x86_64",
        manufacturer = "Google",
        brand = "google",
        device = "emu64xa",
        product = "sdk_gphone64_x86_64",
        hardware = "ranchu",
    )

    @Test fun realPhoneIsNotEmulator() {
        assertFalse(EmulatorSafeMode.isEmulator(honor))
        assertFalse(EmulatorSafeMode.resolve(null, honor))
    }

    @Test fun ciEmulatorDetected() {
        assertTrue(EmulatorSafeMode.isEmulator(ciEmulator))
        assertTrue(EmulatorSafeMode.resolve(null, ciEmulator))
    }

    @Test fun robolectricIsNotEmulator() {
        // Roborazzi screenshots must keep full Liquid Glass.
        val robolectric = EmulatorSafeMode.Signals(
            fingerprint = "robolectric", model = "robolectric",
            manufacturer = "robolectric", brand = "robolectric",
            device = "robolectric", product = "robolectric",
            hardware = "robolectric",
        )
        assertFalse(EmulatorSafeMode.isEmulator(robolectric))
    }

    @Test fun explicitExtraWinsBothWays() {
        assertTrue(EmulatorSafeMode.resolve(true, honor))
        assertFalse(EmulatorSafeMode.resolve(false, ciEmulator))
    }

    @Test fun policyOnlyFlattensInSafeMode() {
        val safe = EmulatorSafeMode.policy(true)
        assertTrue(safe.flatSurfaces && safe.disableGrid && safe.disableGlow)
        assertEquals(
            EmulatorSafeMode.Policy(false, false, false),
            EmulatorSafeMode.policy(false),
        )
    }
}
