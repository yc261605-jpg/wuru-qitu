package com.motonav.app.di

/** 行程發起來源：手機端使用者操作，或 Android Auto 車機操作。 */
enum class TripInitiator { PHONE, CAR }

/**
 * m4：記錄目前行程由誰發起。車機斷線時只停止「車機發起」的行程，
 * 不誤停使用者在手機上自行開啟的巡航／導航。
 */
class TripInitiatorTracker {
    @Volatile
    var current: TripInitiator? = null
        private set

    fun onTripStarted(initiator: TripInitiator) {
        current = initiator
    }

    fun onTripStopped() {
        current = null
    }

    fun shouldStopOnCarDisconnect(): Boolean = current == TripInitiator.CAR
}
