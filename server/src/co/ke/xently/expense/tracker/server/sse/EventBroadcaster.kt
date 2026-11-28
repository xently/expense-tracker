package co.ke.xently.expense.tracker.server.sse

import co.ke.xently.expense.tracker.model.ServerEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

class EventBroadcaster {
    val events: SharedFlow<ServerEvent>
        field = MutableSharedFlow<ServerEvent>(
            replay = 0,
            extraBufferCapacity = 128
        )

    fun broadcast(event: ServerEvent) {
        events.tryEmit(event)
    }
}
