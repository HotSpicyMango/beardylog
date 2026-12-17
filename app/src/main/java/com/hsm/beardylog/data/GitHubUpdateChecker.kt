package com.hsm.beardylog.data

import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/** GitHub Releases를 앱 업데이트 소스로 쓴다. 공개 저장소라 로그인/토큰 없이 REST API만으로 확인할 수 있어서,
 *  기존 Firebase App Distribution(테스터 로그인 필요)보다 오픈 베타에 훨씬 가볍게 맞는다. */
class GitHubUpdateChecker {
    data class ReleaseInfo(
        val versionName: String,
        val notes: String,
        val downloadUrl: String,
        val assetName: String,
        /** APK 크기(바이트). GitHub이 안 알려주면 0 */
        val sizeBytes: Long
    )

    /** 베타 채널을 지원해야 해서, 프리릴리즈/드래프트를 아예 제외하는 /releases/latest 대신
     *  전체 목록(/releases, 최신순)에서 채널에 맞는 첫 항목을 직접 찾는다.
     *  @param includePrereleases 베타 채널이면 true — 프리릴리즈도 업데이트 대상에 포함한다. */
    fun fetchLatestRelease(includePrereleases: Boolean): ReleaseInfo? {
        val json = request("https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases?per_page=$RELEASE_LIST_PAGE_SIZE")
        val releases = JSONArray(json)
        for (index in 0 until releases.length()) {
            val release = releases.optJSONObject(index) ?: continue
            if (release.optBoolean("draft")) continue // 드래프트는 공개 API로는 안 보이지만 혹시 몰라 방어
            if (release.optBoolean("prerelease") && !includePrereleases) continue // 안정 채널은 프리릴리즈 건너뜀
            val info = release.toReleaseInfoOrNull() ?: continue
            return info
        }
        return null
    }

    /** 이 릴리즈에 .apk 에셋이 없으면(아직 빌드 첨부 전 등) null. 최신 릴리즈부터 훑다가 건너뛸 수 있게 한다. */
    private fun JSONObject.toReleaseInfoOrNull(): ReleaseInfo? {
        val tagName = optString("tag_name")
        if (tagName.isBlank()) return null
        val assets = optJSONArray("assets") ?: return null
        var downloadUrl: String? = null
        var assetName: String? = null
        var sizeBytes = 0L
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name")
            if (name.endsWith(".apk", ignoreCase = true)) {
                downloadUrl = asset.optString("browser_download_url").takeIf { it.isNotBlank() }
                assetName = name
                sizeBytes = asset.optLong("size")
                break
            }
        }
        if (downloadUrl == null || assetName == null) return null
        return ReleaseInfo(
            versionName = tagName.removePrefix("v"),
            notes = optString("body").trim(),
            downloadUrl = downloadUrl,
            assetName = assetName,
            sizeBytes = sizeBytes
        )
    }

    /** APK를 [target]에 받는다. 끝까지 받은 뒤에만 [target]으로 옮겨서, 중간에 끊기거나 취소돼도
     *  반쪽짜리 파일을 설치하려 들지 않게 한다.
     *  호출 코루틴이 취소되면 연결을 바로 끊어 막힌 read를 풀려고 한다(Android의 HttpURLConnection은
     *  다른 스레드의 disconnect로 풀리지만, 구현에 따라 read 시간 초과까지 남을 수 있다). 그래서 받는 중인
     *  파일은 다운로드마다 따로 만들고, 취소된 다운로드는 [target]으로 옮기지 않는다. 취소 직후 새로
     *  받기 시작해도 남아 있던 이전 다운로드와 파일이 섞이지 않는다.
     *  @param onProgress (받은 바이트, 전체 바이트 — 서버가 안 알려주면 -1) */
    suspend fun downloadApk(url: String, target: File, onProgress: (Long, Long) -> Unit) = coroutineScope {
        val connection = URL(url).openConnection() as HttpURLConnection
        val dir = target.parentFile ?: throw java.io.IOException("저장할 폴더가 없어요")
        dir.mkdirs()
        // 앱이 받는 도중 종료돼 남은 이전 조각 정리. 취소 후 아직 끝나지 않은 다운로드의 조각을 지워도
        // 그쪽은 어차피 target으로 옮기지 않으니 문제없다.
        dir.listFiles { file -> file.name.endsWith(".part") }?.forEach { it.delete() }
        val partial = File.createTempFile(target.name, ".part", dir)
        // 다른 스레드에서 취소를 기다리다가, 취소되면 연결을 끊어 아래의 막힌 read를 풀어준다.
        val disconnectOnCancel = launch {
            try {
                awaitCancellation()
            } finally {
                connection.disconnect()
            }
        }
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                throw GitHubUpdateException("업데이트 다운로드에 실패했어요 ($responseCode)", responseCode)
            }
            val total = connection.contentLengthLong
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
                    var received = 0L
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        received += read
                        onProgress(received, total)
                    }
                }
            }
            ensureActive() // 취소된 다운로드가 다 받아졌더라도 설치 대상으로 남기지 않는다
            if (!partial.renameTo(target)) throw java.io.IOException("다운로드한 파일을 저장하지 못했어요")
        } finally {
            disconnectOnCancel.cancel()
            connection.disconnect()
            partial.delete()
        }
    }

    private fun request(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            val responseCode = connection.responseCode
            val bytes = (if (responseCode in 200..299) connection.inputStream else connection.errorStream)
                ?.use { it.readBytes() } ?: ByteArray(0)
            if (responseCode !in 200..299) {
                throw GitHubUpdateException("GitHub 업데이트 확인 요청에 실패했어요 ($responseCode)", responseCode)
            }
            return String(bytes, StandardCharsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    class GitHubUpdateException(message: String, val responseCode: Int) : Exception(message)

    companion object {
        private const val REPO_OWNER = "HotSpicyMango"
        private const val REPO_NAME = "beardylog"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 15_000
        private const val DOWNLOAD_BUFFER_SIZE = 64 * 1024
        // 최신 몇 개만 보면 되니 굳이 페이지네이션 없이 한 번에 넉넉히 받아온다.
        private const val RELEASE_LIST_PAGE_SIZE = 5

        /** semver식 비교: 숫자부가 같으면 접미사 없는 정식이 "-bN"보다 새 버전, 베타끼리는 N이 큰 쪽이 새 버전.
         *  베타로 2.0.1-bN을 받은 사람이 같은 번호의 정식 2.0.1로 올라갈 수 있게 하려는 것. */
        fun isNewerVersion(remoteVersion: String, currentVersion: String): Boolean {
            val numbers = compareNumbers(remoteVersion.substringBefore('-'), currentVersion.substringBefore('-'))
            if (numbers != 0) return numbers > 0
            val remoteSuffix = remoteVersion.substringAfter('-', "")
            val currentSuffix = currentVersion.substringAfter('-', "")
            return when {
                remoteSuffix.isEmpty() -> currentSuffix.isNotEmpty()
                currentSuffix.isEmpty() -> false
                else -> (remoteSuffix.removePrefix("b").toIntOrNull() ?: 0) > (currentSuffix.removePrefix("b").toIntOrNull() ?: 0)
            }
        }

        private fun compareNumbers(remote: String, current: String): Int {
            val remoteParts = remote.split('.').map { it.toIntOrNull() ?: 0 }
            val currentParts = current.split('.').map { it.toIntOrNull() ?: 0 }
            for (index in 0 until maxOf(remoteParts.size, currentParts.size)) {
                val diff = remoteParts.getOrElse(index) { 0 }.compareTo(currentParts.getOrElse(index) { 0 })
                if (diff != 0) return diff
            }
            return 0
        }
    }
}
