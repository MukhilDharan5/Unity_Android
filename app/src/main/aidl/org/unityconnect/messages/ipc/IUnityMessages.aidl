package org.unityconnect.messages.ipc;
import org.unityconnect.messages.ipc.IMessageEvents;
interface IUnityMessages {
    String request(String requestJson);
    void registerListener(IMessageEvents listener);
    void unregisterListener(IMessageEvents listener);
}
