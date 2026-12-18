package io.github.kobaaiapps.tsumugi.core;

/** 試験だけの裏口（アプリには入らない＝build.sh は src だけを組む）: Link が実際に繋ぐ先を、にせの PC（127.0.0.1）へ替える。 */
public final class TestHook {
    private TestHook() { }

    public static void dial(String host) {
        Link.testHost = host;
    }
}
