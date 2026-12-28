package dev.sebastiano.ciacola

import java.io.File
import java.net.URLClassLoader
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The test libraries bring a main dispatcher of their own, so code that uses `Dispatchers.Main` works in
 * every test, also when the app has none. This test looks at the libraries that ship with the app.
 */
class AppMainDispatcherTest {
    @Test
    fun theAppHasAMainDispatcher() {
        val classPath = System.getProperty("ciacola.test.appClassPath").split(File.pathSeparator)
        val urls = classPath.map { File(it).toURI().toURL() }.toTypedArray()
        URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { app ->
            val dispatchers = app.loadClass("kotlinx.coroutines.Dispatchers")
            val main = dispatchers.getMethod("getMain").invoke(null)
            val noContext = app.loadClass(EmptyCoroutineContext::class.java.name).getField("INSTANCE").get(null)
            val isDispatchNeeded = app.loadClass("kotlinx.coroutines.CoroutineDispatcher")
                .getMethod("isDispatchNeeded", app.loadClass(CoroutineContext::class.java.name))
            // Throws when the app has no main dispatcher.
            assertTrue(isDispatchNeeded.invoke(main, noContext) as Boolean)
        }
    }
}
