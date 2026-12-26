package com.snipsearch.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.snipsearch.BuildConfig
import com.snipsearch.R
import com.snipsearch.ui.theme.SnipTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A license or notice bundled with the app, readable without network access. */
internal enum class License(@StringRes val title: Int, @StringRes val credit: Int, val asset: String) {
    App(R.string.app_name, R.string.about_app_license, "ocr/LICENSE.txt"),
    Ocr(R.string.about_ocr, R.string.about_ocr_credit, "ocr/NOTICE.txt"),
    Translation(R.string.about_translation, R.string.about_translation_credit, "translation/NOTICE.txt"),
    OnnxRuntime(R.string.about_onnx, R.string.about_onnx_credit, "ocr/onnxruntime-LICENSE.txt"),
    OnnxNotices(R.string.about_onnx_notices, R.string.about_onnx_notices_credit, "ocr/onnxruntime-ThirdPartyNotices.txt"),
    Zxing(R.string.about_zxing, R.string.about_zxing_credit, "ocr/LICENSE.txt"),
    AndroidX(R.string.about_androidx, R.string.about_androidx_credit, "ocr/LICENSE.txt"),
    Kotlin(R.string.about_kotlin, R.string.about_kotlin_credit, "ocr/LICENSE.txt"),
    ;

    fun paragraphs(context: Context): List<String> =
        reflow(context.assets.open(asset).bufferedReader().use { it.readText() })
}

/** Joins lines that were wrapped for a wide terminal, so they wrap to the phone instead. */
internal fun reflow(text: String): List<String> = text.lines()
    .fold(mutableListOf<StringBuilder>() to true) { (paragraphs, startNew), raw ->
        val line = raw.trim()
        if (line.isNotEmpty()) {
            if (startNew) paragraphs += StringBuilder(line) else paragraphs.last().append(' ').append(line)
        }
        paragraphs to (line.length < WRAPPED_LINE)
    }.first.map { it.toString() }

private const val WRAPPED_LINE = 60

/** Which build this is, who made its parts, and where the source is. */
class AboutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SnipTheme {
                SettingsPage(stringResource(R.string.about_title), onBack = ::finish) {
                    SettingsRow(
                        stringResource(R.string.about_version),
                        stringResource(R.string.about_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                    )
                    SettingsRow(stringResource(R.string.about_build), stringResource(buildLabel(BuildConfig.BUILD_TYPE)))
                    SettingsRow(
                        stringResource(R.string.about_source),
                        stringResource(R.string.about_source_url).removePrefix("https://"),
                        onClick = ::openSource,
                        icon = R.drawable.ic_north_east,
                    )
                    SettingsSection(stringResource(R.string.about_licenses))
                    for (license in License.entries) {
                        SettingsRow(
                            stringResource(license.title),
                            stringResource(license.credit),
                            onClick = { startActivity(LicenseActivity.intent(this@AboutActivity, license)) },
                        )
                    }
                    SettingsRow(
                        stringResource(R.string.about_trademarks),
                        stringResource(R.string.about_trademarks_body),
                    )
                }
            }
        }
    }

    private fun openSource() {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.about_source_url))).addCategory(Intent.CATEGORY_BROWSABLE),
            )
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.about_no_browser, Toast.LENGTH_SHORT).show()
        }
    }
}

@StringRes
internal fun buildLabel(type: String): Int = when (type) {
    "release" -> R.string.about_build_release
    "dogfood" -> R.string.about_build_dogfood
    else -> R.string.about_build_debug
}

/** The text of one [License]. */
class LicenseActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val license = License.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_LICENSE) }
        if (license == null) {
            finish()
            return
        }
        setContent {
            // The ONNX Runtime notices are a few hundred kilobytes.
            val paragraphs by produceState(emptyList<String>()) {
                value = withContext(Dispatchers.IO) { license.paragraphs(applicationContext) }
            }
            SnipTheme {
                SettingsFrame(stringResource(license.title), onBack = ::finish) {
                    LazyColumn(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        items(paragraphs) {
                            Text(
                                it,
                                Modifier.widthIn(max = ReadingWidth).fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val EXTRA_LICENSE = "license"

        internal fun intent(context: Context, license: License): Intent =
            Intent(context, LicenseActivity::class.java).putExtra(EXTRA_LICENSE, license.name)
    }
}
