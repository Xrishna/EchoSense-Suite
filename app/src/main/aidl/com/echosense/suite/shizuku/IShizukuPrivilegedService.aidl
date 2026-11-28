package com.echosense.suite.shizuku;

interface IShizukuPrivilegedService {
    void destroy() = 16777114;
    String getCapabilityProbeJson();
    String queryAudioPlaybackDump();
    String queryThermalAndCpuStats();
    String runShellCommand(String command);
    boolean injectInputKeyEvent(int keyCode, int action);
    boolean injectMotionTap(float x, float y);
    int setStreamVolumeSafe(int streamType, int index, int flags);
    boolean setDisplayKeepOn(boolean enabled);
}
