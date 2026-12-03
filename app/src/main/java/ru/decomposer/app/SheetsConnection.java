package ru.decomposer.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.IntentSender;
import android.net.Uri;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.Scope;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

final class SheetsConnection {
    private static final int REQUEST_AUTHORIZATION = 1050;
    private static final String SHEET_ID = "1PQ29vEgVFYjgztOamJPcr7J1rptIMt20bZ1C1AtyT6Q";
    private static final String DRIVE_FILE = "https://www.googleapis.com/auth/drive.file";
    private static final String SHEET_MIME = "application/vnd.google-apps.spreadsheet";
    private final Activity activity;
    private boolean busy;

    SheetsConnection(Activity activity) {
        this.activity = activity;
    }

    void connect() {
        if (busy) return;
        busy = true;
        AuthorizationRequest request = AuthorizationRequest.builder()
            .setRequestedScopes(Collections.singletonList(new Scope(DRIVE_FILE)))
            .setOptOutIncludingGrantedScopes(true)
            .setPrompt(AuthorizationRequest.Prompt.CONSENT | AuthorizationRequest.Prompt.SELECT_ACCOUNT)
            .addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_OAUTH_TRIGGER, "true")
            .addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_MIMETYPES, SHEET_MIME)
            .addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_FILE_IDS, SHEET_ID)
            .build();
        Identity.getAuthorizationClient(activity).authorize(request)
            .addOnSuccessListener(this::handleAuthorization)
            .addOnFailureListener(error -> finish(authorizationError(error)));
    }

    private void handleAuthorization(AuthorizationResult result) {
        if (result.hasResolution()) {
            PendingIntent pending = result.getPendingIntent();
            if (pending == null) {
                finish("Google не вернул окно подтверждения доступа.");
                return;
            }
            try {
                activity.startIntentSenderForResult(pending.getIntentSender(), REQUEST_AUTHORIZATION,
                    null, 0, 0, 0);
            } catch (IntentSender.SendIntentException error) {
                finish("Не удалось открыть окно подтверждения Google.");
            }
            return;
        }
        String token = result.getAccessToken();
        if (token == null || token.isEmpty()) {
            finish("Google не предоставил доступ к таблице.");
            return;
        }
        new Thread(() -> {
            String message = checkHeaders(token);
            activity.runOnUiThread(() -> finish(message));
        }, "decomposer-sheets-check").start();
    }

    void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_AUTHORIZATION) return;
        if (resultCode != Activity.RESULT_OK || data == null) {
            finish("Подключение отменено или Google не подтвердил доступ.");
            return;
        }
        try {
            handleAuthorization(Identity.getAuthorizationClient(activity)
                .getAuthorizationResultFromIntent(data));
        } catch (ApiException error) {
            finish(authorizationError(error));
        }
    }

    private String checkHeaders(String token) {
        Uri endpoint = Uri.parse("https://sheets.googleapis.com/v4/spreadsheets/" + SHEET_ID
            + "/values:batchGet").buildUpon()
            .appendQueryParameter("ranges", "'Проекты'!A1:B1")
            .appendQueryParameter("ranges", "'Задачи'!A1:P1")
            .build();
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(endpoint.toString()).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(12000);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            int status = connection.getResponseCode();
            if (status == 401) return "Google отклонил авторизацию. Повтори проверку.";
            if (status == 403 || status == 404) {
                return "Таблица не открылась (HTTP " + status + "). Проверь аккаунт и выбор таблицы «Декомпозитор».";
            }
            if (status != 200) return "Google Таблицы вернули ошибку HTTP " + status + ".";
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream body = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[2048];
                int count;
                while ((count = input.read(buffer)) != -1) body.write(buffer, 0, count);
                JSONObject response = new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
                JSONArray ranges = response.getJSONArray("valueRanges");
                JSONArray projects = headers(ranges.getJSONObject(0));
                JSONArray tasks = headers(ranges.getJSONObject(1));
                if (!SHEET_ID.equals(response.optString("spreadsheetId"))
                    || !"ID проекта".equals(projects.optString(0))
                    || !"Название".equals(projects.optString(1))
                    || !"ID задачи".equals(tasks.optString(0))
                    || !"ID проекта".equals(tasks.optString(15))) {
                    return "Таблица доступна, но заголовки не совпадают с ожидаемой структурой.";
                }
                return "Таблица подключена. Заголовки листов «Проекты» и «Задачи» проверены.";
            }
        } catch (IOException error) {
            return "Не удалось связаться с Google Таблицами. Проверь интернет и повтори.";
        } catch (org.json.JSONException error) {
            return "Google Таблицы вернули неожиданный ответ. Проверь наличие листов «Проекты» и «Задачи».";
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static JSONArray headers(JSONObject range) {
        JSONArray rows = range.optJSONArray("values");
        JSONArray first = rows == null ? null : rows.optJSONArray(0);
        return first == null ? new JSONArray() : first;
    }

    private String authorizationError(Exception error) {
        return error instanceof ApiException
            ? "Не удалось получить доступ через Google. Код: " + ((ApiException) error).getStatusCode()
            : "Не удалось получить доступ через Google.";
    }

    private void finish(String message) {
        busy = false;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        new AlertDialog.Builder(activity).setTitle("Google Таблица").setMessage(message)
            .setPositiveButton("ОК", null).show();
    }
}
