// QR をカメラで読む部品（ZXing で読む）。
package io.github.kobaaiapps.tsumugi;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;

import io.github.kobaaiapps.tsumugi.core.Txt;

/**
 * 1.65: 連携の QR を写す（Camera2 の後ろのカメラ・映しは TextureView・読むのは ZXing core を同梱＝Google Play 開発者サービスの
 * 無い電話でも動く）。読めた字は1回だけ主の糸で onText へ。close() でカメラを放す（頁を出る・画面が裏へ回る時）。
 * カメラの許し（CAMERA）は呼ぶ側がその時だけ聞いてから open する。
 */
final class QrCam {
    interface Got {
        void onText(String s);

        void onFail(String why);
    }

    private final Context ctx;
    private final TextureView view;
    private final Got got;
    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread th;
    private Handler bg;
    private CameraDevice cam;
    private CameraCaptureSession ses;
    private ImageReader reader;
    private volatile boolean done, closed;
    private final QRCodeReader qr = new QRCodeReader();
    private final Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
    private byte[] yBuf;

    private static volatile QrCam live;   // 今写している物（QrTextReceiver の試しの入れ口）

    /** 試し（adb からだけ）: 今写している物へ、読めた字として渡す。写していなければ false。 */
    static boolean inject(final String s) {
        final QrCam q = live;
        if (q == null || q.closed || q.done) return false;
        q.done = true;
        q.main.post(new Runnable() { public void run() { if (!q.closed) q.got.onText(s); } });
        return true;
    }

    QrCam(Context ctx, TextureView view, Got got) {
        this.ctx = ctx;
        this.view = view;
        this.got = got;
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Arrays.asList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
    }

    /** 映しの面ができていれば開く（できていなければできた時に開く）。 */
    void start() {
        if (view.isAvailable()) open();
        else view.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { open(); }
            public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {}
            public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { close(); return true; }
            public void onSurfaceTextureUpdated(SurfaceTexture s) {}
        });
    }

    private void fail(final String why) {
        main.post(new Runnable() { public void run() { if (!closed) got.onFail(why); } });
    }

    @SuppressLint("MissingPermission")
    private void open() {
        if (closed || cam != null) return;
        CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
        try {
            String id = null;
            Size size = null;
            for (String c : cm.getCameraIdList()) {
                CameraCharacteristics ch = cm.getCameraCharacteristics(c);
                Integer face = ch.get(CameraCharacteristics.LENS_FACING);
                if (face == null || face != CameraCharacteristics.LENS_FACING_BACK) continue;
                StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map == null) continue;
                size = pick(map.getOutputSizes(ImageFormat.YUV_420_888));
                id = c;
                break;
            }
            if (id == null || size == null) {
                fail(Txt.t("a_cam_no_back"));
                return;
            }
            th = new HandlerThread("qrcam");
            th.start();
            bg = new Handler(th.getLooper());
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                public void onImageAvailable(ImageReader r) { decode(r); }
            }, bg);
            final Size sz = size;
            cm.openCamera(id, new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice d) {
                    if (closed) {
                        d.close();
                        return;
                    }
                    cam = d;
                    live = QrCam.this;
                    session(sz);
                }

                public void onDisconnected(CameraDevice d) {
                    d.close();
                    cam = null;
                }

                public void onError(CameraDevice d, int e) {
                    d.close();
                    cam = null;
                    fail(Txt.f("a_cam_open_code", e));
                }
            }, bg);
        } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
            fail(Txt.t("a_cam_open"));
        }
    }

    /** 読むのに十分で重くない大きさ（長い辺 1280 前後・横長）。 */
    static Size pick(Size[] all) {
        if (all == null || all.length == 0) return null;
        Size best = null;
        for (Size s : all) {
            int l = Math.max(s.getWidth(), s.getHeight());
            if (l > 1600 || l < 480) continue;
            if (best == null || Math.abs(l - 1280) < Math.abs(Math.max(best.getWidth(), best.getHeight()) - 1280)) best = s;
        }
        return best != null ? best : all[all.length - 1];
    }

    private void session(Size sz) {
        try {
            SurfaceTexture st = view.getSurfaceTexture();
            if (st == null) return;
            st.setDefaultBufferSize(sz.getWidth(), sz.getHeight());
            final Surface prev = new Surface(st);
            final CaptureRequest.Builder b = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(prev);
            b.addTarget(reader.getSurface());
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            cam.createCaptureSession(Arrays.asList(prev, reader.getSurface()), new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession s) {
                    if (closed || cam == null) {
                        s.close();
                        return;
                    }
                    ses = s;
                    try {
                        s.setRepeatingRequest(b.build(), null, bg);
                    } catch (CameraAccessException | IllegalStateException e) {
                        fail(Txt.t("a_cam_preview"));
                    }
                }

                public void onConfigureFailed(CameraCaptureSession s) {
                    fail(Txt.t("a_cam_preview"));
                }
            }, bg);
        } catch (CameraAccessException | IllegalStateException e) {
            fail(Txt.t("a_cam_preview"));
        }
    }

    private void decode(ImageReader r) {
        Image img;
        try {
            img = r.acquireLatestImage();
        } catch (IllegalStateException e) {
            return;
        }
        if (img == null) return;
        try {
            if (done || closed) return;
            int w = img.getWidth(), h = img.getHeight();
            Image.Plane pl = img.getPlanes()[0];
            ByteBuffer buf = pl.getBuffer();
            int rs = pl.getRowStride();
            if (yBuf == null || yBuf.length != w * h) yBuf = new byte[w * h];
            for (int y = 0; y < h; y++) {   // 行の幅（rowStride）が絵の幅より広い時もある
                buf.position(y * rs);
                buf.get(yBuf, y * w, w);
            }
            String s = read(yBuf, w, h);
            if (s != null && !done) {
                done = true;
                final String t = s;
                main.post(new Runnable() { public void run() { if (!closed) got.onText(t); } });
            }
        } catch (RuntimeException e) {
            // 1 枚読めないだけ＝次の枚
        } finally {
            img.close();
        }
    }

    private String read(byte[] y, int w, int h) {
        try {
            PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(y, w, h, 0, 0, w, h, false);
            Result res = qr.decode(new BinaryBitmap(new HybridBinarizer(src)), hints);
            return res.getText();
        } catch (Exception e) {   // NotFound・Checksum・Format＝この枚には無い
            return null;
        } finally {
            qr.reset();
        }
    }

    /** もう一度読めるように（読めた中身を断った時）。 */
    void again() {
        done = false;
    }

    void close() {
        closed = true;
        if (live == this) live = null;
        try {
            if (ses != null) ses.close();
        } catch (RuntimeException ignored) {
        }
        ses = null;
        if (cam != null) cam.close();
        cam = null;
        if (reader != null) reader.close();
        reader = null;
        if (th != null) th.quitSafely();
        th = null;
    }
}
