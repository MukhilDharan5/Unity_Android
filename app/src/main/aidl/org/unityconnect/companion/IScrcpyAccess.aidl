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
 String bluetoothInventory() = 8;
 String controlBluetooth(String action, String id, String profile, boolean enabled) = 9;
 String runShell(String requestId, String script, int timeoutSeconds, IBinder ownerToken) = 10;
 void cancelShell(String requestId) = 11;
 void remoteInput(String action, String data) = 12;
 void startPhoneInput(String kind, String requestId) = 13;
 void startVirtual(in ParcelFileDescriptor server, String scid, IBinder ownerToken) = 14;
 void startDisplay(in ParcelFileDescriptor server, String scid, boolean desktop, IBinder ownerToken) = 15;
 int openDesktop(String scid) = 16;
 String launchDesktopApp(String scid, String packageName) = 17;
 void startDesktop(in ParcelFileDescriptor server, String scid, String mode, IBinder ownerToken) = 18;
 boolean setWifiTethering(boolean enabled) = 19;
 void destroy() = 16777114;
}
