import fluxo.io.rad.RandomAccessData
import fluxo.io.rad.open
import kotlin.test.Test
import kotlin.test.assertContentEquals

/**
 * The library's `js("…")` code is compiled into the consumer's own JavaScript, by the consumer's
 * compiler: only a consumer can show that it still finds what it refers to.
 */
class WasmJsFileTest {
    @Test
    fun readsAFileThroughThePublishedArtifact() {
        val path = writeTempFile("0123456789")
        val out = ByteArray(4)
        RandomAccessData.open(path).use { it.readFully(out, position = 3) }
        assertContentEquals("3456".encodeToByteArray(), out)
    }
}

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun writeTempFile(text: String): String = js(
    """{
        const fs = process.getBuiltinModule('node:fs');
        const dir = fs.mkdtempSync(process.getBuiltinModule('node:os').tmpdir() + '/consumer-');
        fs.writeFileSync(dir + '/data', text);
        return dir + '/data';
    }""",
)
