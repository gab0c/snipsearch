package android.webkit

/** Only this package may construct a [WebResourceError]; WebView is its only other source. */
class SyntheticWebError(private val code: Int) : WebResourceError() {
    override fun getErrorCode() = code
    override fun getDescription() = "synthetic"
}
