package dev.droidopenpilot.vision;

/** Only digest-pinned networks. Aliases intentionally share assets, not a running state. */
enum Network {
    RELEASE("openpilot 1.0.1", "", -1.71115f, -2.55396f, 12.85685f),
    ICHIRO("IchiroPilot · 旧単眼 CPU", "ichiro/", -1.54203f, -1.24394f, 18.01415f),
    DRAGON("dragonpilot · 2段モデル", "dragon/", -1.352711f, -2.383272f, 2.137053f),
    CHEDDAR("FrogPilot · Cheddar", "cheddar/", -1.745317f, -2.336938f, 14.876095f),
    SMOKED("FrogPilot · Smoked Cheddar", "smoked/", -1.71115f, -2.55396f, 12.85685f),
    STAR("StarPilot · NewestSunnyUpdate", "star/", -1.592620f, -4.763417f, .967298f),
    ARNE("ArnePilot 0.8.3 · 旧単眼 CPU", "arne/", -1.685666f, -.067827f, 17.232138f),
    SATO("AlexandreSato · 旧単眼 CPU", "sato/", -1.305778f, -1.678756f, 17.823603f),
    SUNNY("sunnypilot · 公式と同じ重み", RELEASE),
    ZOOM("ZoomPilot · 公式と同じ重み", RELEASE),
    ERICH("ErichMoraga · 公式と同じ重み", RELEASE),
    CRUMBLY("FrogPilot · Crumbly Cheddar · 公式と同じ重み", RELEASE);

    final String title, prefix;
    final float left, score, distance;

    Network(String title, String prefix, float left, float score, float distance) {
        this.title=title;
        this.prefix=prefix;
        this.left=left;
        this.score=score;
        this.distance=distance;
    }

    Network(String title, Network source) {
        this(title,source.prefix,source.left,source.score,source.distance);
    }

    int channels() { return this==DRAGON || this==STAR ? 1024 : 512; }
    boolean singleLens() { return this==ICHIRO || this==ARNE || this==SATO; }
    boolean usesPlan() { return singleLens() || channels()==1024; }

    static Network selected(String name) {
        for (Network n : values()) if (n.name().equals(name)) return n;
        return RELEASE;
    }
}
