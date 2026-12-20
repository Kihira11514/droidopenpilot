package dev.droidopenpilot.vision;

/** Only digest-pinned, matching supercombo schemas are packaged. */
enum Network {
    RELEASE("openpilot 1.0.1", "", -1.71115f, -2.55396f, 12.85685f),
    ICHIRO("IchiroPilot · 旧単眼 CPU", "ichiro/", -1.54203f, -1.24394f, 18.01415f),
    DRAGON("dragonpilot · 2段モデル", "dragon/", -1.352711f, -2.383272f, 2.137053f),
    CHEDDAR("FrogPilot · Cheddar", "cheddar/", -1.745317f, -2.336938f, 14.876095f),
    SMOKED("FrogPilot · Smoked Cheddar", "smoked/", -1.71115f, -2.55396f, 12.85685f);

    final String title, prefix;
    final float left, score, distance;

    Network(String title, String prefix, float left, float score, float distance) {
        this.title = title;
        this.prefix = prefix;
        this.left = left;
        this.score = score;
        this.distance = distance;
    }

    int channels() { return this==DRAGON ? 1024 : 512; }
    boolean usesPlan() { return this==ICHIRO || this==DRAGON; }

    static Network selected(String name) {
        for (Network n : values()) if (n.name().equals(name)) return n;
        return RELEASE;
    }
}
