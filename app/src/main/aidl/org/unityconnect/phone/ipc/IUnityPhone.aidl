package org.unityconnect.phone.ipc;
import org.unityconnect.phone.ipc.IPhoneEvents;
interface IUnityPhone {
    String request(String requestJson);
    void registerListener(IPhoneEvents listener);
    void unregisterListener(IPhoneEvents listener);
}
