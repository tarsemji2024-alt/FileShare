package com.tarsem.fileshare;

import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;

/** SdpObserver with empty default methods. */
abstract class SdpAdapter implements SdpObserver {
    @Override public void onCreateSuccess(SessionDescription desc) { }
    @Override public void onSetSuccess() { }
    @Override public void onCreateFailure(String error) { }
    @Override public void onSetFailure(String error) { }
}
