package com.echosense.suite.shizuku;

interface IShizukuPrivilegedService {
    String getCapabilityProbeJson() = 2;
    String queryAudioPlaybackDump() = 3;
    String queryThermalAndCpuStats() = 4;
    String runShellCommand(String command) = 5;
    boolean injectInputKeyEvent(int keyCode, int action) = 6;
    boolean injectMotionTap(float x, float y) = 7;
    int setStreamVolumeSafe(int streamType, int index, int flags) = 8;
    boolean setDisplayKeepOn(boolean enabled) = 9;
    void destroy() = 16777114;
}
