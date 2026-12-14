package com.enoogo.materiallong.service.gesture

import com.enoogo.materiallong.service.gesture.model.ControlledScrollCommand

interface GestureDispatcher {
    fun sendGesture(command: ControlledScrollCommand, callback: (Boolean) -> Unit): Boolean
    fun sendCancelGesture(): Boolean
}
