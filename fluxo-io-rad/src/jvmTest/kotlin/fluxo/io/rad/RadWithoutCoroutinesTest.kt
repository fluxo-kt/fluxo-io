package fluxo.io.rad

import java.io.File
import java.net.URLClassLoader
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** kotlinx-coroutines is optional: a Java project without it must still read every file source. */
internal class RadWithoutCoroutinesTest {

    @Rule
    @JvmField
    val temporary = TemporaryFolder()

    @Test
    fun blockingReadsNeedNoCoroutinesLibrary() {
        val bytes = ByteArray(100) { (it * 31 + 7).toByte() }
        val file = temporary.newFile().also { it.writeBytes(bytes) }
        val classpath = System.getProperty("java.class.path").split(File.pathSeparator)
            .filter { "kotlinx-coroutines" !in it }
            .map { File(it).toURI().toURL() }
        URLClassLoader(
            classpath.toTypedArray(), ClassLoader.getSystemClassLoader().parent,
        ).use { loader ->
            assertFailsWith<ClassNotFoundException> {
                loader.loadClass("kotlinx.coroutines.BuildersKt")
            }
            val fileOnly = listOf<Class<*>>(File::class.java)
            val factories = loader.loadClass("fluxo.io.rad.Rad").methods
                .filter { it.name.startsWith("for") && it.parameterTypes.toList() == fileOnly }
            assertEquals(7, factories.size, "file factories: ${factories.map { it.name }}")
            val type = loader.loadClass("fluxo.io.rad.RandomAccessData")
            val readAllBytes = type.getMethod("readAllBytes")
            val readBuffer =
                type.getMethod("read", ByteBuffer::class.java, Long::class.javaPrimitiveType)
            for (factory in factories) {
                (factory.invoke(null, file) as AutoCloseable).use { rad ->
                    assertContentEquals(bytes, readAllBytes.invoke(rad) as ByteArray, factory.name)
                    val buffer = ByteBuffer.allocate(bytes.size)
                    assertEquals(bytes.size, readBuffer.invoke(rad, buffer, 0L), factory.name)
                    assertContentEquals(bytes, buffer.array(), factory.name)
                }
            }
        }
    }
}
