package org.unityconnect.companion;
import android.os.ParcelFileDescriptor;
interface IScrcpyAccess {
 void start(in ParcelFileDescriptor server, String scid, boolean control, IBinder ownerToken) = 0;
 ParcelFileDescriptor openChannel(String scid) = 1;
 void heartbeat(String scid) = 2;
 void stop(String scid) = 3;
 void wakeAndDismiss() = 4;
 void unlockWithCredential(in ParcelFileDescriptor server, String credential) = 5;
 String mediaOutputs() = 6;
 String selectMediaOutput(String id) = 7;
 void destroy() = 16777114;
}
