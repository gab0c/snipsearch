package com.snipsearch.security

import android.content.Context
import android.security.NetworkSecurityPolicy
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NetworkSecurityConfigTest {
    /** Android 16 leaves Certificate Transparency off unless the app asks for it. Its own parser reads the config here. */
    @Test
    fun certificateTransparencyIsRequiredOnAndroid16() {
        val context = RuntimeEnvironment.getApplication()
        val config = NetworkSecurityPolicy::class.java
            .getMethod("getApplicationConfigForPackage", Context::class.java, String::class.java)
            .invoke(null, context, context.packageName)!!
        val required = config.javaClass
            .getMethod("isCertificateTransparencyVerificationRequired", String::class.java)
            .invoke(config, "example.com") as Boolean

        assertTrue(required)
    }
}
