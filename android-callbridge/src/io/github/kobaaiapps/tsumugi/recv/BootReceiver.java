package io.github.kobaaiapps.tsumugi.recv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 再起動の後（BOOT_COMPLETED＝鍵を一度開けた後）と、アプリを更新した後（MY_PACKAGE_REPLACED＝更新で常駐が止まる）に待ち受けを起こし直す。
 * どちらもシステムしか送れない知らせ。受け手の役が入の時だけ起きる。
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(a);
        if (!boot && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
        Context app = c.getApplicationContext();
        // 回線の役の待ちの係（0.4b・発信を許した受け手がある時だけ動く）
        io.github.kobaaiapps.tsumugi.LineWait.ensure(app, boot ? "再起動の後" : "更新の後");   // 記録
        // 0.5.8: 回線の電話で話した通話もつむぎが録る（入の時・再起動の後は係を起こして録音アプリを休ませる。更新の後は UpdatedReceiver が通話の無い時に伝える）
        if (boot) io.github.kobaaiapps.tsumugi.RecMode.afterBoot(app);
        if (!RecvStore.enabled(app)) return;
        RecvService.start(app, boot ? "再起動の後" : "更新の後");   // 記録
    }
}
