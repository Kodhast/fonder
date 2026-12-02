package se.kodhast.fonder.testing

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/**
 * Beräkningsdispatchern i ViewModel-testerna: kör allt på testets egen [delegate] (samma klocka,
 * deterministiskt) men räknar hur många gånger arbete skickats hit. Ett test som ser [dispatches]
 * över noll vet att beräkningen faktiskt flyttades från huvudtråden – en ViewModel som räknar
 * direkt i `viewModelScope` hade aldrig gått via den.
 */
class CountingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
    var dispatches = 0
        private set

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatches++
        delegate.dispatch(context, block)
    }
}
