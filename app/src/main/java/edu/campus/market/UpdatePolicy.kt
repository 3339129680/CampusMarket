package edu.campus.market

internal data class Release(
    val versionCode: Int,
    val versionName: String,
    val packageName: String,
    val signer: String,
    val notes: String,
    val sha256: String,
    val size: Long,
    val mode: String
) {
    val required get() = mode == "required"

    fun matches(pkg: String, certificate: String) =
        packageName == pkg && signer == certificate && versionCode > 0 &&
            mode in setOf("optional", "required") && sha256.matches(Regex("[0-9a-f]{64}")) &&
            size in 1..10_485_760L && notes.length in 1..800 && versionName.length in 1..64

    fun shouldPrompt(installed: Int, skipped: String?, manual: Boolean) =
        versionCode > installed && (required || manual || skipped != sha256)
}
