# The relay's start, which the adb shell calls by name (RELAY_START): nothing in the app does.
-keep class nl.stouthart.audiolyse.Relay {
    public static void main(java.lang.String[]);
}
