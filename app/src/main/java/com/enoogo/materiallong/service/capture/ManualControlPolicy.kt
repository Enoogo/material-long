package com.enoogo.materiallong.service.capture

import com.enoogo.materiallong.domain.model.ManualControl

internal object ManualControlPolicy {
    fun resolve(overlayAvailable: Boolean): ManualControl =
        if (overlayAvailable) ManualControl.OVERLAY else ManualControl.UNAVAILABLE
}
