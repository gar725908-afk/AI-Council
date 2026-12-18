package ai.hybrid.commandcenter.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusUpdateCheckerTest {
    private val checker = NexusUpdateChecker()
    private fun release(tag: String) = JSONObject().put("tag_name", tag).put("assets",
        JSONArray().put(JSONObject().put("name","NEXUS-Android.apk")
            .put("browser_download_url","https://github.com/gar725908-afk/AI-Council/releases/download/$tag/NEXUS-Android.apk")
            .put("digest","sha256:" + "a".repeat(64))))

    @Test fun latestInstallableAndroidReleaseWins() {
        val list = JSONArray().put(release("v9.0.0")).put(release("nexus-v0.8.9"))
            .put(release("nexus-v0.9.0").put("draft",true)).put(release("nexus-v0.8.15"))
            .put(release("nexus-v0.8.16").put("prerelease",true))
            .put(release("nexus-v0.8.17").put("assets",JSONArray()))
        val update = checker.selectRelease(list,"0.8.14") as NexusUpdateResult.Available
        assertEquals("0.8.15",update.release.version)
        assertTrue(checker.selectRelease(list,"0.8.15") is NexusUpdateResult.UpToDate)
        assertTrue(checker.selectRelease(list,"0.9.0") is NexusUpdateResult.UpToDate)
    }

    @Test(expected = java.io.IOException::class) fun unsignedMetadataIsIgnored() {
        val item = release("nexus-v0.8.16")
        item.getJSONArray("assets").getJSONObject(0).remove("digest")
        checker.selectRelease(JSONArray().put(item),"0.8.14")
    }
}
