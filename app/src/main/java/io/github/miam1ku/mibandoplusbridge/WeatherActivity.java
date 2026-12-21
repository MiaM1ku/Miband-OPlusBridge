// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge;

import androidx.appcompat.app.AppCompatActivity;
import android.content.Intent;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.Copy;
import io.github.miam1ku.mibandoplusbridge.integration.AirQualityClient;
import io.github.miam1ku.mibandoplusbridge.integration.OpenMeteoAirQuality;
import io.github.miam1ku.mibandoplusbridge.integration.WaqiAirQuality;
import io.github.miam1ku.mibandoplusbridge.integration.WeatherSnapshotProvider;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.service.WeatherSync;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.text.DateFormat;
import java.util.Date;

/** Reviews source weather and submits delivery through the shared live service. */
public final class WeatherActivity extends AppCompatActivity {
    private static final String AIR_QUALITY_TITLE = "空气质量（海外城市）";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private BridgeScreen screen;
    private TextView status;
    private TextView delivery;
    private TextView association;
    private TextView airQualityHint;
    private TextView waqiState;
    private TextView airSummary;
    private Button waqiEdit;
    private boolean airQualityWriting;
    private Button send;
    private Button review;
    private Button clearReview;
    private volatile BandWeatherEncoder.Sample ready;
    private boolean running;
    private final ContentObserver updates = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { refreshSnapshot(); }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        screen = BridgeScreen.attach(this, "天气同步", true);
        LinearLayout source = screen.section("OHealth 天气");
        status = screen.bodyText(source, "正在读取 OHealth 天气…");
        screen.caption(source, "使用 OHealth 已有的天气和定位，天气和地点有效后即可发送到手环。");
        screen.filled(source, "获取当前位置天气", this::requestWeather);
        screen.textButton(source, "打开 OHealth", this::openHealth);
        LinearLayout band = screen.section("手环");
        delivery = screen.bodyText(band, "发送后，在手环上看一眼城市、温度和预报。");
        send = screen.filled(band, "发送到手环", this::sendWeather);
        review = screen.outlined(band, "核对手环城市", this::inspectCities);
        // Rarely needed: only for cities whose OHealth weather comes without air quality.
        BridgeScreen.Fold fold = screen.foldCard(AIR_QUALITY_TITLE, "");
        airSummary = fold.summary();
        LinearLayout air = fold.content();
        screen.caption(air, "OPPO 健康的天气里，海外城市通常暂无空气质量，手环上会显示「0 优」，这只是占位。"
                + "打开下面任一来源即可补上真实数值。");
        screen.divider(air);
        // One button: applying for a token or clearing it lives in the dialog it opens.
        waqiEdit = screen.buttonItem(air, "WAQI", "监测站实测，更准；需要免费 token", "填写", this::editWaqiToken);
        waqiState = screen.caption(air, "");
        screen.setTone(waqiState, BridgeScreen.Tone.POSITIVE);
        screen.detailText(screen.details(air, "详细说明"), "用附近监测站的实测值，最贴近身边的实际空气。"
                + "token 在 aqicn.org 免费申请（要邮箱），和你的 WAQI 账号绑定，WAQI 能把每次查询的大致位置和这个账号对应起来。"
                + "附近 50 公里内暂无监测站，或站点数据超过 2 小时时，这一来源会跳过。");
        screen.divider(air);
        var lookup = screen.switchItem(air, "Open-Meteo", "模式预报，免注册，覆盖更全");
        lookup.setChecked(WeatherSnapshotProvider.airQualityLookup(this));
        lookup.setOnCheckedChangeListener((button, checked) -> {
            if (!airQualityWriting) applyAirQualityLookup(button, checked);
        });
        screen.detailText(screen.details(air, "详细说明"), "匿名使用，任何地方都有数值。"
                + "它是模型预报（全球约 45 公里网格），和身边的实测值可能有出入。");
        screen.divider(air);
        airQualityHint = screen.caption(air, "");
        airQualityHint.setVisibility(android.view.View.GONE);
        screen.caption(air, "两个都开时先用 WAQI，它缺数据时改用 Open-Meteo。"
                + "两者都只收到约 10 公里精度的位置，数值按美国标准 AQI。");
        screen.caption(air, "监测站数据：World Air Quality Index Project（aqicn.org）及各地环境监测机构。"
                + "模式数据：Open-Meteo.com（CC BY 4.0），基于哥白尼大气监测服务（CAMS）的预报。");
        screen.textButton(air, "aqicn.org", () -> openLink("https://aqicn.org/"));
        screen.textButton(air, "Open-Meteo.com", () -> openLink("https://open-meteo.com/"));
        refreshAirQualityState();
        LinearLayout city = screen.section("城市关联");
        association = screen.bodyText(city, "");
        clearReview = screen.textButton(city, "解除城市关联", this::clearAssociation);
        refreshAssociation();
        review.setEnabled(false);
        clearReview.setEnabled(false);
        send.setEnabled(false);
        getContentResolver().registerContentObserver(WeatherSnapshotProvider.UPDATED, false, updates);
        refreshSnapshot();
    }

    @Override protected void onResume() {
        super.onResume();
        if (status != null) refreshSnapshot();
    }

    private void requestWeather() {
        if (worker.isShutdown()) return;
        status.setText("正在获取当前位置天气，上一份有效天气会继续保留。");
        BandLiveService.refreshWeather(this);
        worker.execute(() -> {
            try {
                getContentResolver().call(WeatherSnapshotProvider.URI, "requestRefresh", null, null);
            } catch (RuntimeException unavailable) {
                main.post(() -> { if (!isDestroyed()) status.setText("打开一次 OHealth，再点「获取当前位置天气」。"); });
            }
            refreshSnapshot();
        });
    }

    private void applyAirQualityLookup(android.widget.CompoundButton toggle, boolean enabled) {
        if (!WeatherSnapshotProvider.setAirQualityLookup(this, enabled)) {
            airQualityWriting = true;
            toggle.setChecked(!enabled);
            airQualityWriting = false;
            airHint("开关状态保存中断，再拨一次即可。");
            return;
        }
        airHint(enabled ? "已打开，正在按新设置获取天气。" : "已关闭，正在按新设置获取天气。");
        refreshAirQualityState();
        requestWeather();
    }

    private void refreshAirQualityState() {
        String token = WeatherSnapshotProvider.waqiToken(this);
        boolean openMeteo = WeatherSnapshotProvider.airQualityLookup(this);
        airSummary.setText(token != null && openMeteo ? "已启用：WAQI，Open-Meteo 备用"
                : token != null ? "已启用：WAQI"
                : openMeteo ? "已启用：Open-Meteo"
                : "手环显示「0 优」时，展开这里补上空气质量");
        waqiState.setVisibility(token == null ? android.view.View.GONE : android.view.View.VISIBLE);
        if (token != null) {
            waqiState.setText("已启用 · token 尾号 " + token.substring(Math.max(0, token.length() - 4)));
        }
        waqiEdit.setText(token == null ? "填写" : "管理");
        waqiEdit.setContentDescription(token == null ? "填写 WAQI token" : "管理 WAQI token");
    }

    /** The line under the sources that answers the last change; hidden until there is something to say. */
    private void airHint(CharSequence text) {
        airQualityHint.setText(text);
        airQualityHint.setVisibility(text.length() == 0 ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    private void editWaqiToken() {
        var input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setHint("WAQI token");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        int pad = BridgeScreen.dp(this, 20);
        var frame = new android.widget.FrameLayout(this);
        frame.setPadding(pad, 0, pad, 0);
        frame.addView(input);
        boolean saved = WeatherSnapshotProvider.waqiToken(this) != null;
        var dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(saved ? "更换 WAQI token" : "填写 WAQI token")
                .setMessage((saved ? "输入新的 token 后保存，或清除现在这个。"
                        : "第一次使用时，点「申请 token」在 aqicn.org 免费申请，需要邮箱。")
                        + "保存前会用这个 token 向 WAQI 查一次它的示例城市（上海），你的位置留在手机上。")
                .setView(frame)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (shown, which) -> saveWaqiToken(input.getText().toString().trim()));
        if (saved) dialog.setNeutralButton("清除 token", (shown, which) -> clearWaqiToken());
        else dialog.setNeutralButton("申请 token", (shown, which) -> openLink(WaqiAirQuality.TOKEN_PAGE));
        dialog.show();
    }

    private void saveWaqiToken(String token) {
        if (!WaqiAirQuality.acceptableToken(token)) {
            airHint("token 只能包含字母、数字和 . _ -，改好后再保存。");
            return;
        }
        if (worker.isShutdown()) return;
        airHint("正在向 WAQI 确认 token…");
        worker.execute(() -> {
            WaqiAirQuality.TokenCheck check = WaqiAirQuality.check(token, AirQualityClient::download);
            boolean saved = check != WaqiAirQuality.TokenCheck.REJECTED
                    && WeatherSnapshotProvider.setWaqiToken(this, token);
            main.post(() -> {
                if (isDestroyed()) return;
                airHint(switch (check) {
                    case REJECTED -> "WAQI 认为这个 token 无效，换一个再保存。";
                    case ACCEPTED -> saved ? "token 已保存，正在按新设置获取天气。" : "token 保存中断，再保存一次即可。";
                    case UNKNOWN -> saved ? "token 已先保存，等 WAQI 恢复后会自动使用。空气质量一直显示「暂无」的话，检查一下 token。"
                            : "token 保存中断，再保存一次即可。";
                });
                refreshAirQualityState();
                if (saved) requestWeather();
            });
        });
    }

    private void clearWaqiToken() {
        boolean cleared = WeatherSnapshotProvider.setWaqiToken(this, null);
        airHint(cleared ? "WAQI token 已清除，正在按新设置获取天气。" : "清除中断，再点一次即可。");
        refreshAirQualityState();
        if (cleared) requestWeather();
    }

    private void openLink(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))); }
        catch (RuntimeException unavailable) { airHint("先装一个浏览器，再打开这个链接。"); }
    }

    private void openHealth() {
        Intent launcher = getPackageManager().getLaunchIntentForPackage("com.heytap.health");
        if (launcher == null) { status.setText("安装 OPPO 健康后即可获取天气。"); return; }
        try { startActivity(launcher); }
        catch (RuntimeException unavailable) { status.setText("从手机桌面打开 OPPO 健康即可。"); }
    }

    private void refreshSnapshot() {
        if (worker.isShutdown()) return;
        worker.execute(() -> {
            BandWeatherEncoder.Sample valid = null;
            String message;
            Bundle response = null;
            try {
                response = getContentResolver().call(WeatherSnapshotProvider.URI, "getSnapshot", null, null);
                if (response == null) throw new IllegalStateException("WEATHER_SOURCE_UNAVAILABLE");
                String source = sourceText(response);
                valid = WeatherSync.freshSample(response);
                message = "城市：" + valid.cityName() + " / " + valid.locationName()
                        + "\n" + airQualityText(response, valid)
                        + "\n来源更新时间：" + time(response.getLong("updatedAtMs", 0))
                        + "\n天气发布时间：" + time(valid.publishedAtMs())
                        + "\n逐日：" + valid.daily().size() + " 天，逐时：" + valid.hourly().size()
                        + " 小时，可以发送。"
                        + (source.isEmpty() ? "" : "\n" + source + "；以上快照仍可发送。");
            } catch (Exception invalid) {
                valid = null;
                String stored = storedWeather(response);
                String source = response == null ? sourceStatus() : sourceText(response);
                message = stored.isEmpty() ? "点「获取当前位置天气」取一份天气。" + (source.isEmpty() ? "" : "\n" + source + "。")
                        : stored + (source.isEmpty() ? "" : "\n" + source + "。");
            }
            var sync = getSharedPreferences("weather-sync", 0);
            String deliveryCode = sync.getString("status", "");
            String deliveryText = "发送后，在手环上看一眼城市、温度和预报。";
            if ("WEATHER_TRANSPORT_CONFIRMED".equals(deliveryCode)) {
                deliveryText = "上次送达：" + time(sync.getLong("confirmedAtMs", 0))
                        + "\n在手环上看一眼城市、温度和预报。";
            } else if (!deliveryCode.isEmpty() && !"WEATHER_CITIES_READY".equals(deliveryCode)
                    && !"WEATHER_READING_CITIES".equals(deliveryCode)) {
                deliveryText = Copy.weatherError(deliveryCode);
            }
            BandWeatherEncoder.Sample captured = valid;
            String result = message;
            String deliveryResult = deliveryText;
            main.post(() -> {
                if (isDestroyed()) return;
                ready = captured;
                send.setEnabled(captured != null && !running);
                review.setEnabled(captured != null && !running);
                clearReview.setEnabled(!running);
                if (!running) {
                    status.setText(result);
                    delivery.setText(deliveryResult);
                }
                refreshAssociation();
            });
        });
    }

    private String airQualityText(Bundle response, BandWeatherEncoder.Sample sample) {
        String earlier = "";
        if (response.getBoolean("airQualityStale", false)) {
            earlier = response.getBoolean("pending", false)
                    ? "\n这是按上一次设置取得的空气质量，正在按新设置重新获取。"
                    : "\n这是按上一次设置取得的空气质量，点「获取当前位置天气」按新设置重新获取。";
        }
        if (sample.aqi() == null) {
            boolean looked = WeatherSnapshotProvider.airQualityLookup(this)
                    || WeatherSnapshotProvider.waqiToken(this) != null;
            return "空气质量：暂无，手环上显示「0 优」作为占位"
                    + (looked ? "" : "。展开下方「" + AIR_QUALITY_TITLE + "」可以补上") + earlier;
        }
        String source = "OPPO 健康";
        try {
            var raw = new org.json.JSONObject(response.getString("snapshot", ""));
            String named = raw.optString("aqiSource", "");
            if (OpenMeteoAirQuality.SOURCE.equals(named)) source = "Open-Meteo.com 模式预报";
            else if (WaqiAirQuality.SOURCE.equals(named)) {
                String credit = raw.optString("aqiCredit", "");
                source = "WAQI 监测站" + (credit.isEmpty() ? "" : "，数据：" + credit);
            }
        } catch (Exception ignored) {
            // The sample above already parsed; a missing source name only changes the label.
        }
        return "空气质量：" + sample.aqi() + " " + BandWeatherEncoder.airQualityLevel(sample.aqi())
                + "（" + source + "）" + earlier;
    }

    private static String storedWeather(Bundle response) {
        if (response == null) return "";
        String raw = response.getString("snapshot", "");
        if (raw == null || raw.isBlank()) return "";
        try {
            BandWeatherEncoder.Sample sample = BandWeatherEncoder.parse(new org.json.JSONObject(raw));
            return "手机已保存天气：" + sample.cityName() + " / " + sample.locationName()
                    + "\n发布时间：" + time(sample.publishedAtMs())
                    + "\n逐日：" + sample.daily().size() + " 天，逐时：" + sample.hourly().size()
                    + " 小时。点「获取当前位置天气」刷新后即可发送。";
        } catch (Exception ignored) {
            return "手机保存着一份旧天气，点「获取当前位置天气」刷新后即可发送。";
        }
    }

    private void sendWeather() { submitWeather(false); }

    private void inspectCities() { submitWeather(true); }

    private void submitWeather(boolean inspect) {
        BandWeatherEncoder.Sample sample = ready;
        if (sample == null || running) return;
        running = true;
        send.setEnabled(false);
        review.setEnabled(false);
        clearReview.setEnabled(false);
        delivery.setText(inspect ? "正在读取手环城市…" : "正在通过现有连接发送天气…");
        BandLiveService.requestWeather(this, sample, inspect).whenComplete((ignored, error) -> main.post(() -> {
            running = false;
            if (isDestroyed()) return;
            send.setEnabled(ready != null);
            review.setEnabled(ready != null);
            clearReview.setEnabled(true);
            String code = failureCode(error);
            if (error == null) {
                delivery.setText(inspect ? reviewText(sample)
                        : "天气已送达手环。在手环上看一眼城市、温度和预报，预报以上方的发布时间为准。");
            } else delivery.setText(Copy.weatherError(code));
            refreshAssociation();
            if ((error == null && inspect) || "WEATHER_CITY_CONFIRMATION_REQUIRED".equals(code)) showCityChoices(sample);
        }));
    }

    private static String failureCode(Throwable error) {
        if (error == null) return "";
        while ((error instanceof java.util.concurrent.CompletionException
                || error instanceof java.util.concurrent.ExecutionException) && error.getCause() != null) error = error.getCause();
        if (error instanceof WeatherSync.Failure failure) return failure.code;
        String message = error.getMessage();
        return message != null && message.matches("[A-Z_]{1,80}") ? message : "WEATHER_UNAVAILABLE";
    }

    private static String time(long value) { return DateFormat.getDateTimeInstance().format(new Date(value)); }

    private static String sourceText(Bundle response) {
        return Copy.weatherSource(response.getString("status", ""), response.getBoolean("pending", false));
    }

    private String sourceStatus() {
        try {
            Bundle response = getContentResolver().call(WeatherSnapshotProvider.URI, "getSnapshot", null, null);
            return response == null ? Copy.weatherSource("UNAVAILABLE", false) : sourceText(response);
        } catch (RuntimeException unavailable) { return Copy.weatherSource("UNAVAILABLE", false); }
    }

    private void showCityChoices(BandWeatherEncoder.Sample sample) {
        var prefs = getSharedPreferences("weather-city-review", 0);
        if (!sample.locationKey().equals(prefs.getString("sourceKey", ""))
                || !sample.cityName().equals(prefs.getString("sourceCity", ""))
                || !sample.locationName().equals(prefs.getString("sourcePlace", ""))) {
            delivery.setText("OHealth 的城市有变化，点「核对手环城市」重新关联。");
            return;
        }
        int count = prefs.getInt("bandCount", 0);
        if (count == 0) return;
        String[] choices = new String[count];
        String[] codes = new String[count];
        String[] names = new String[count];
        for (int i = 0; i < count; i++) {
            codes[i] = prefs.getString("bandCode" + i, "");
            names[i] = prefs.getString("bandName" + i, "");
            choices[i] = names[i] + "\n" + codes[i];
        }
        new MaterialAlertDialogBuilder(this).setTitle("选择手环城市").setItems(choices, (dialog, index) -> {
            String code = codes[index];
            String name = names[index];
            new MaterialAlertDialogBuilder(this).setTitle("确认城市关联？")
                    .setMessage("OHealth：" + sample.cityName() + " / " + sample.locationName()
                            + "\n编号：" + sample.locationKey() + "\n手环城市：" + name + "\n编号：" + code
                            + "\n温度：" + sample.temperature() + ("f".equals(sample.unit()) ? "℉" : "℃")
                            + "\n时区：" + sample.timezone()
                            + "\n逐日：" + sample.daily().size() + " 天，逐时：" + sample.hourly().size() + " 小时")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确认关联", (choice, ignored) -> {
                        boolean saved = prefs.edit().putString("confirmedSourceKey", sample.locationKey())
                                .putString("confirmedSourceCity", sample.cityName())
                                .putString("confirmedSourcePlace", sample.locationName())
                                .putString("confirmedBandCode", code).putString("confirmedBandName", name).commit();
                        delivery.setText(saved ? "城市关联已确认，可以发送天气。每次发送都会再核对两端城市。" : "城市关联保存中断，再确认一次即可。");
                        refreshAssociation();
                    })
                    .show();
        }).show();
    }

    private String reviewText(BandWeatherEncoder.Sample sample) {
        var prefs = getSharedPreferences("weather-city-review", 0);
        var text = new StringBuilder("OHealth：").append(sample.cityName()).append(" / ")
                .append(sample.locationName()).append("\n编号：").append(sample.locationKey());
        for (int i = 0; i < prefs.getInt("bandCount", 0); i++) {
            text.append("\n手环城市：").append(prefs.getString("bandName" + i, ""))
                    .append("\n编号：").append(prefs.getString("bandCode" + i, ""));
        }
        return text.toString();
    }


    private void clearAssociation() {
        getSharedPreferences("weather-city-review", 0).edit()
                .remove("confirmedSourceKey").remove("confirmedSourceCity").remove("confirmedSourcePlace")
                .remove("confirmedBandCode").remove("confirmedBandName").commit();
        delivery.setText("城市关联已解除。下次发送时会重新核对城市。");
        refreshAssociation();
    }

    private void refreshAssociation() {
        var prefs = getSharedPreferences("weather-city-review", 0);
        String bandName = prefs.getString("confirmedBandName", "");
        String sourceCity = prefs.getString("confirmedSourceCity", "");
        boolean linked = !bandName.isEmpty();
        association.setText(linked ? "已关联：OHealth " + sourceCity + " → 手环 " + bandName
                : "发送时会自动核对两端城市。手环有多个城市时，点「核对手环城市」选一个关联。");
        clearReview.setVisibility(linked ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    @Override protected void onDestroy() {
        getContentResolver().unregisterContentObserver(updates);
        worker.shutdown();
        super.onDestroy();
    }
}
