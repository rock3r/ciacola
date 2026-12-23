package dev.bnorm.storyboard.easel.export

import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineExceptionHandler

/**
 * Notes what an offscreen scene throws while it recomposes or runs its effects. Add it to the scene's
 * coroutine context and call [throwIfFailed] after each render.
 *
 * Only the scene's first composition throws to its caller. Later, an exception stops the scene's
 * recomposer and cancels its coroutines, but `render` goes on returning the last content. Without this
 * check an export would repeat that frame to the end and report success.
 */
class OffscreenSceneFailure : AbstractCoroutineContextElement(CoroutineExceptionHandler), CoroutineExceptionHandler {
    /** The first exception, or `null` while the scene is alive. */
    @Volatile
    var cause: Throwable? = null
        private set

    override fun handleException(context: CoroutineContext, exception: Throwable) {
        if (cause == null) cause = exception
    }

    /** Throws an [IOException] when the scene has stopped. */
    fun throwIfFailed() {
        val failure = cause ?: return
        throw IOException("a slide could not be drawn (${failure.message ?: failure::class.simpleName})", failure)
    }
}
