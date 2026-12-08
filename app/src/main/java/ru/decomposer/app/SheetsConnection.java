package ru.decomposer.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.IntentSender;
import android.net.Uri;
import android.os.Bundle;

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
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.time.Instant;

final class SheetsConnection {
    private static final int REQUEST_AUTHORIZATION = 1050;
    private static final String SHEET_ID = "1PQ29vEgVFYjgztOamJPcr7J1rptIMt20bZ1C1AtyT6Q";
    private static final String TEST_SHEET_ID = "1Krs1kzNn8nkDVKYxKqZRYYY9ptbd81NFj7JptaVNoxc";
    private static final String TEST_PROJECT = "f6158423-63a9-4c54-8805-52f080b19cbb";
    private static final String TEST_TASK = "c406c2eb-fcf5-4964-abe1-0b61a0ed8d92";
    private static final String API = "https://sheets.googleapis.com/v4/spreadsheets/";
    private static final String PROJECT_ROW = "'Проекты'!A2:B2";
    private static final String TASK_ROW = "'Задачи'!A2:P2";
    private static final String DRIVE_FILE = "https://www.googleapis.com/auth/drive.file";
    private static final String SHEET_MIME = "application/vnd.google-apps.spreadsheet";
    private final MainActivity activity;
    private boolean busy;
    private boolean foreground;
    private boolean automatic;
    private boolean syncPending;
    private boolean applyingWorkingPull;
    private boolean pickerPending;
    private boolean pickerAttempted;
    private String authorizationAccount;
    private String lastAutomaticError;
    private String lastWorkingSnapshot;
    private final android.os.Handler scheduler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable syncAutomatically = this::startAutomaticSync;
    private enum Action { CHECK, CREATE_TEST, READ_TEST, EXPORT_TEST, IMPORT_TEST, SEND_TEST_STATUS, PREVIEW, INITIAL_UPLOAD, UPDATE_WORKING, PULL_WORKING }
    private Action action = Action.CHECK;
    private String testToken;
    private String exportProjectId;
    private String statusTaskId;

    SheetsConnection(MainActivity activity) {
        this.activity = activity;
    }

    void save(Bundle state) {
        state.putString("sheets_action", action.name());
        state.putString("sheets_export_project", exportProjectId);
        state.putString("sheets_status_task", statusTaskId);
        state.putBoolean("sheets_picker_pending", pickerPending);
        state.putBoolean("sheets_picker_attempted", pickerAttempted);
    }

    void restore(Bundle state) {
        if (state != null) {
            action = Action.valueOf(state.getString("sheets_action", Action.CHECK.name()));
            exportProjectId = state.getString("sheets_export_project");
            statusTaskId = state.getString("sheets_status_task");
            pickerPending = state.getBoolean("sheets_picker_pending");
            pickerAttempted = state.getBoolean("sheets_picker_attempted");
            busy = pickerPending;
        }
    }

    void connect() {
        if (busy) {
            android.widget.Toast.makeText(activity, "Обмен с Google Таблицей уже идёт.",
                android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        authorize(Action.CHECK);
    }

    void syncNow() {
        if (busy) {
            android.widget.Toast.makeText(activity, "Обмен с Google Таблицей уже идёт.",
                android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        if (!workingLinked()) {
            connect();
            return;
        }
        scheduler.removeCallbacks(syncAutomatically);
        syncPending = false;
        android.widget.Toast.makeText(activity, "Синхронизация…", android.widget.Toast.LENGTH_SHORT).show();
        authorize(Action.PULL_WORKING);
    }

    void onResume() {
        foreground = true;
        lastWorkingSnapshot = workingFingerprint();
        requestAutomaticSync(1200);
    }

    void onPause() {
        foreground = false;
        scheduler.removeCallbacks(syncAutomatically);
    }

    void onLocalSave() {
        if (!workingLinked()) return;
        String snapshot = workingFingerprint();
        boolean changed = snapshot == null || !snapshot.equals(lastWorkingSnapshot);
        lastWorkingSnapshot = snapshot;
        if (changed && !applyingWorkingPull) requestAutomaticSync(1800);
    }

    private String workingFingerprint() {
        try {
            return activity.workingPreviewRows().toString() + activity.workingDeletedIds();
        } catch (org.json.JSONException error) {
            return null;
        }
    }

    private android.content.SharedPreferences connectionPreferences() {
        return activity.getSharedPreferences("sheets_connection", android.content.Context.MODE_PRIVATE);
    }

    private boolean workingLinked() {
        return connectionPreferences().getBoolean("working_linked", false);
    }

    private void requestAutomaticSync(long delay) {
        if (!workingLinked()) return;
        syncPending = true;
        schedulePending(delay);
    }

    private void schedulePending(long delay) {
        if (!foreground || busy || !syncPending) return;
        scheduler.removeCallbacks(syncAutomatically);
        scheduler.postDelayed(syncAutomatically, delay);
    }

    private void startAutomaticSync() {
        if (!foreground || busy || !syncPending || activity.isFinishing() || activity.isDestroyed()) return;
        syncPending = false;
        automatic = true;
        busy = true;
        action = Action.PULL_WORKING;
        authorizeWorkingSilently();
    }

    private void authorize(Action requestedAction) {
        if (busy) return;
        busy = true;
        action = requestedAction;
        pickerAttempted = false;
        if (isWorkingAction(action)) {
            authorizeWorkingSilently();
        } else if (action != Action.CREATE_TEST && testToken != null) {
            runCheck(action, testToken);
        } else {
            authorizePicker();
        }
    }

    private AuthorizationRequest.Builder baseAuthorizationRequest() {
        return AuthorizationRequest.builder()
            .setRequestedScopes(Collections.singletonList(new Scope(DRIVE_FILE)))
            .setOptOutIncludingGrantedScopes(true);
    }

    private void authorizeWorkingSilently() {
        AuthorizationRequest.Builder builder = baseAuthorizationRequest();
        String accountName = connectionPreferences().getString("working_account", "");
        if (!accountName.isEmpty()) builder.setAccount(new android.accounts.Account(accountName, "com.google"));
        Identity.getAuthorizationClient(activity).authorize(builder.build())
            .addOnSuccessListener(result -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (result.hasResolution() || result.getAccessToken() == null) {
                    if (automatic) finish("Для синхронизации снова подключи рабочую таблицу.");
                    else authorizePicker();
                } else {
                    handleAuthorization(result);
                }
            })
            .addOnFailureListener(error -> {
                boolean networkError = error instanceof ApiException && ((ApiException) error).getStatusCode() == 7;
                if (!automatic && action == Action.CHECK && !networkError) authorizePicker();
                else finishWorkingAttempt(authorizationError(error), networkError);
            });
    }

    private void authorizePicker() {
        pickerAttempted = true;
        AuthorizationRequest request = baseAuthorizationRequest()
            .setPrompt(AuthorizationRequest.Prompt.CONSENT | AuthorizationRequest.Prompt.SELECT_ACCOUNT)
            .addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_OAUTH_TRIGGER, "true")
            .addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_MIMETYPES, SHEET_MIME)
            .addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_FILE_IDS,
                isWorkingAction(action) ? SHEET_ID : TEST_SHEET_ID)
            .build();
        Identity.getAuthorizationClient(activity).authorize(request)
            .addOnSuccessListener(this::handleAuthorization)
            .addOnFailureListener(error -> finish(authorizationError(error)));
    }

    private void handleAuthorization(AuthorizationResult result) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (result.hasResolution()) {
            PendingIntent pending = result.getPendingIntent();
            if (pending == null) {
                finish("Google не вернул окно подтверждения доступа.");
                return;
            }
            try {
                pickerPending = true;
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
        if (action == Action.CHECK) {
            com.google.android.gms.auth.api.signin.GoogleSignInAccount account = result.toGoogleSignInAccount();
            authorizationAccount = account == null ? null : account.getEmail();
        } else if (!isWorkingAction(action)) {
            testToken = token;
        }
        runCheck(action, token);
    }

    private static boolean isWorkingAction(Action action) {
        return action == Action.CHECK || action == Action.PREVIEW || action == Action.INITIAL_UPLOAD || action == Action.UPDATE_WORKING || action == Action.PULL_WORKING;
    }

    private void runCheck(Action requestedAction, String token) {
        if (requestedAction == Action.PULL_WORKING) {
            java.util.Map<String, Integer> versions = activity.receivedWorkingVersions();
            new Thread(() -> pullWorkingTasks(token, versions), "decomposer-working-pull").start();
            return;
        }
        if (requestedAction == Action.UPDATE_WORKING) {
            confirmWorkingUpdate(token);
            return;
        }
        if (requestedAction == Action.INITIAL_UPLOAD) {
            confirmInitialUpload(token);
            return;
        }
        if (requestedAction == Action.PREVIEW) {
            try {
                JSONArray local = activity.workingPreviewRows();
                new Thread(() -> previewWorkingTable(local, token), "decomposer-sheets-preview").start();
            } catch (org.json.JSONException error) {
                finish("Не удалось подготовить локальный список задач.");
            }
            return;
        }
        if (requestedAction == Action.SEND_TEST_STATUS) {
            String id = statusTaskId;
            new Thread(() -> sendTestStatus(id, token), "decomposer-sheets-status").start();
            return;
        }
        if (requestedAction == Action.IMPORT_TEST) {
            new Thread(() -> importProject(token), "decomposer-sheets-import").start();
            return;
        }
        if (requestedAction == Action.EXPORT_TEST) {
            try {
                JSONArray rows = activity.exportProjectRows(exportProjectId);
                if (rows.getJSONArray(1).length() > 999) {
                    finish("Тестовая выгрузка поддерживает до 999 задач.");
                    return;
                }
                new Thread(() -> exportProject(rows, token), "decomposer-sheets-export").start();
            } catch (org.json.JSONException | IllegalArgumentException error) {
                finish("Не удалось подготовить выбранный проект к выгрузке.");
            }
            return;
        }
        new Thread(() -> {
            if (requestedAction == Action.CHECK) {
                String message = checkHeaders(token);
                activity.runOnUiThread(() -> {
                    if (message.startsWith("Таблица подключена.")) {
                        android.content.SharedPreferences.Editor settings = connectionPreferences().edit()
                            .putBoolean("working_linked", true);
                        if (authorizationAccount != null && !authorizationAccount.isEmpty()) {
                            settings.putString("working_account", authorizationAccount);
                        } else if (pickerAttempted) {
                            settings.remove("working_account");
                        }
                        settings.apply();
                        lastWorkingSnapshot = workingFingerprint();
                        lastAutomaticError = null;
                        finish("Рабочая таблица подключена. Автосинхронизация включена.");
                        requestAutomaticSync(1200);
                    } else if (!pickerAttempted && (message.contains("HTTP 403") || message.contains("HTTP 404"))) {
                        authorizePicker();
                    } else {
                        finish(message);
                    }
                });
            } else {
                testExchange(requestedAction, token);
            }
        }, "decomposer-sheets-check").start();
    }

    void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_AUTHORIZATION) return;
        pickerPending = false;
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

    private void testExchange(Action requestedAction, String token) {
        String message;
        try {
            JSONArray rows = testRows(token);
            JSONArray project = headers(rows.getJSONObject(0));
            JSONArray task = headers(rows.getJSONObject(1));
            if (requestedAction == Action.CREATE_TEST && project.length() == 0 && task.length() == 0) {
                String now = Instant.now().toString();
                JSONArray testTask = new JSONArray()
                    .put(TEST_TASK).put(TEST_TASK).put("").put("Проверка с телефона")
                    .put("").put("Обычная").put("Не начата").put(1).put(0)
                    .put(now).put(now).put(1).put(false).put("").put("Android: тест").put(TEST_PROJECT);
                JSONArray data = new JSONArray()
                    .put(valueRange(PROJECT_ROW, new JSONArray().put(TEST_PROJECT).put("Тестовый проект")))
                    .put(valueRange(TASK_ROW, testTask));
                requestJson(API + TEST_SHEET_ID + "/values:batchUpdate", token,
                    new JSONObject().put("valueInputOption", "RAW").put("data", data));
                rows = testRows(token);
                project = headers(rows.getJSONObject(0));
                task = headers(rows.getJSONObject(1));
            }
            if (project.length() == 0 && task.length() == 0) {
                message = "Тестовой задачи пока нет. Сначала создай её из приложения.";
            } else if (!TEST_PROJECT.equals(project.optString(0))
                || !TEST_TASK.equals(task.optString(0))
                || !TEST_TASK.equals(task.optString(1))
                || !TEST_PROJECT.equals(task.optString(15))
                || task.optString(3).trim().isEmpty()) {
                message = "В тестовых строках обнаружены неожиданные данные.";
            } else if (requestedAction == Action.READ_TEST) {
                String name = task.optString(3);
                String status = task.optString(6);
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    finish(activity.importTestTask(TEST_PROJECT, TEST_TASK, name, status));
                });
                return;
            } else {
                message = "Тестовая задача найдена в таблице.\n\nНазвание: " + task.optString(3);
            }
        } catch (HttpError error) {
            if (error.status == 401) {
                activity.runOnUiThread(() -> testToken = null);
                message = "Доступ к тестовой таблице истёк. Повтори проверку.";
            } else {
                message = "Тестовая таблица вернула HTTP " + error.status
                    + ". Проверь аккаунт и выбор файла «Декомпозитор · тест обмена».";
            }
        } catch (IOException error) {
            message = "Не удалось связаться с Google Таблицами. Повтори проверку при доступном интернете.";
        } catch (org.json.JSONException error) {
            message = "Тестовая таблица вернула неожиданный ответ.";
        }
        String result = message;
        activity.runOnUiThread(() -> finish(result));
    }

    private JSONArray testRows(String token) throws IOException, org.json.JSONException {
        Uri endpoint = Uri.parse(API + TEST_SHEET_ID + "/values:batchGet").buildUpon()
            .appendQueryParameter("ranges", PROJECT_ROW)
            .appendQueryParameter("ranges", TASK_ROW).build();
        return requestJson(endpoint.toString(), token, null).getJSONArray("valueRanges");
    }

    private static JSONObject valueRange(String range, JSONArray row) throws org.json.JSONException {
        return new JSONObject().put("range", range).put("values", new JSONArray().put(row));
    }

    private void exportProject(JSONArray snapshot, String token) {
        String message;
        try {
            JSONArray project = snapshot.getJSONArray(0);
            JSONArray tasks = snapshot.getJSONArray(1);
            JSONArray requests = new JSONArray()
                .put(exportUpdate(201, 2, new JSONArray().put(project)))
                .put(exportUpdate(202, 16, tasks));
            requestJson(API + TEST_SHEET_ID + ":batchUpdate", token,
                new JSONObject().put("requests", requests));
            JSONArray saved = readExport(token);
            boolean verified = matchesRows(new JSONArray().put(project), saved.getJSONObject(0), 2)
                && matchesRows(tasks, saved.getJSONObject(1), 16);
            message = verified ? "Выгрузка проверена: " + project.getString(1)
                + "\nЗадач: " + tasks.length() : "Запись выполнена, но проверка строк выявила расхождение.";
        } catch (HttpError error) {
            if (error.status == 401) activity.runOnUiThread(() -> testToken = null);
            message = "Ошибка тестовой выгрузки HTTP " + error.status
                + ". Проверь доступ к тестовой таблице и повтори.";
        } catch (IOException | org.json.JSONException error) {
            message = "Не удалось подтвердить выгрузку. Повтори проверку при доступном интернете.";
        }
        String result = message;
        activity.runOnUiThread(() -> finish(result));
    }

    private JSONArray readExport(String token) throws IOException, org.json.JSONException {
        Uri endpoint = Uri.parse(API + TEST_SHEET_ID + "/values:batchGet").buildUpon()
            .appendQueryParameter("ranges", "'Выгрузка проектов'!A2:B1000")
            .appendQueryParameter("ranges", "'Выгрузка задач'!A2:P1000")
            .appendQueryParameter("valueRenderOption", "UNFORMATTED_VALUE").build();
        return requestJson(endpoint.toString(), token, null).getJSONArray("valueRanges");
    }

    private void importProject(String token) {
        try {
            JSONArray data = readExport(token);
            JSONArray projects = data.getJSONObject(0).optJSONArray("values");
            if (projects == null || projects.length() != 1) {
                activity.runOnUiThread(() -> finish("Для импорта нужна выгрузка одного проекта."));
                return;
            }
            JSONArray project = projects.getJSONArray(0);
            JSONArray taskRows = data.getJSONObject(1).optJSONArray("values");
            JSONArray tasks = taskRows == null ? new JSONArray() : taskRows;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                try {
                    finish(activity.importExportedProject(project, tasks));
                } catch (IllegalArgumentException | org.json.JSONException error) {
                    finish("Импорт отклонён: " + error.getMessage());
                }
            });
        } catch (HttpError error) {
            activity.runOnUiThread(() -> {
                if (error.status == 401) testToken = null;
                finish("Ошибка чтения тестовой таблицы HTTP " + error.status + ".");
            });
        } catch (IOException | org.json.JSONException error) {
            activity.runOnUiThread(() -> finish("Не удалось прочитать выгрузку из тестовой таблицы."));
        }
    }

    private void sendTestStatus(String id, String token) {
        String message;
        try {
            JSONArray rows = readExport(token).getJSONObject(1).getJSONArray("values");
            int index = findExportRow(rows, id);
            JSONArray row = rows.getJSONArray(index);
            if (!"Обычная".equals(row.optString(5)) || row.optInt(8, -1) != 0
                || row.optBoolean(12, true)) {
                throw new IllegalArgumentException("Для проверки нужна обычная активная задача с прогрессом 0%.");
            }
            for (int i = 0; i < rows.length(); i++) {
                if (id.equals(rows.getJSONArray(i).optString(2))) {
                    throw new IllegalArgumentException("Задача в таблице содержит подзадачи.");
                }
            }
            String previous = row.optString(6);
            if ("Не начата".equals(previous)) {
                // One header row and a zero-based index in the returned data rows.
                JSONObject start = new JSONObject().put("sheetId", 202)
                    .put("rowIndex", index + 1).put("columnIndex", 6);
                JSONObject cell = new JSONObject().put("userEnteredValue",
                    new JSONObject().put("stringValue", "В работе"));
                JSONObject update = new JSONObject().put("start", start)
                    .put("rows", new JSONArray().put(new JSONObject().put("values", new JSONArray().put(cell))))
                    .put("fields", "userEnteredValue");
                requestJson(API + TEST_SHEET_ID + ":batchUpdate", token,
                    new JSONObject().put("requests", new JSONArray().put(new JSONObject().put("updateCells", update))));
            } else if (!"В работе".equals(previous)) {
                throw new IllegalArgumentException("Статус в таблице изменился. Строка не перезаписана.");
            }
            JSONArray saved = readExport(token).getJSONObject(1).getJSONArray("values");
            JSONArray verified = saved.getJSONArray(findExportRow(saved, id));
            if (!"В работе".equals(verified.optString(6))) {
                throw new IllegalArgumentException("Не удалось подтвердить записанный статус.");
            }
            message = "Статус проверен в таблице: «В работе».\n" + verified.optString(3);
        } catch (HttpError error) {
            if (error.status == 401) activity.runOnUiThread(() -> testToken = null);
            message = "Ошибка тестовой записи HTTP " + error.status + ".";
        } catch (IllegalArgumentException error) {
            message = error.getMessage();
        } catch (IOException | org.json.JSONException error) {
            message = "Не удалось подтвердить статус в тестовой таблице.";
        }
        String result = message;
        activity.runOnUiThread(() -> finish(result));
    }

    private static int findExportRow(JSONArray rows, String id) throws org.json.JSONException {
        int index = -1;
        for (int i = 0; i < rows.length(); i++) {
            if (id != null && id.equals(rows.getJSONArray(i).optString(0))) {
                if (index >= 0) throw new IllegalArgumentException("ID задачи в таблице повторяется.");
                index = i;
            }
        }
        if (index < 0) throw new IllegalArgumentException("Задача с этим ID не найдена в тестовой таблице.");
        return index;
    }

    private static JSONObject exportUpdate(int sheetId, int columns, JSONArray source)
        throws org.json.JSONException {
        JSONObject range = new JSONObject().put("sheetId", sheetId)
            .put("startRowIndex", 1).put("endRowIndex", 1000)
            .put("startColumnIndex", 0).put("endColumnIndex", columns);
        return new JSONObject().put("updateCells", new JSONObject().put("range", range)
            .put("rows", cellRows(source)).put("fields", "userEnteredValue"));
    }

    private static JSONArray cellRows(JSONArray source) throws org.json.JSONException {
        JSONArray rows = new JSONArray();
        for (int i = 0; i < source.length(); i++) {
            JSONArray cells = new JSONArray();
            JSONArray row = source.getJSONArray(i);
            for (int j = 0; j < row.length(); j++) {
                Object value = row.get(j);
                JSONObject data = new JSONObject();
                if (value instanceof Boolean) data.put("boolValue", value);
                else if (value instanceof Number) data.put("numberValue", value);
                else data.put("stringValue", value);
                cells.put(new JSONObject().put("userEnteredValue", data));
            }
            rows.put(new JSONObject().put("values", cells));
        }
        return rows;
    }

    private static boolean matchesRows(JSONArray expected, JSONObject result, int columns)
        throws org.json.JSONException {
        JSONArray actual = result.optJSONArray("values");
        if (actual == null) return expected.length() == 0;
        if (actual.length() != expected.length()) return false;
        for (int i = 0; i < expected.length(); i++) {
            JSONArray expectedRow = expected.getJSONArray(i);
            JSONArray actualRow = actual.getJSONArray(i);
            for (int j = 0; j < columns; j++) {
                if (!expectedRow.optString(j, "").equals(actualRow.optString(j, ""))) return false;
            }
        }
        return true;
    }

    private void previewWorkingTable(JSONArray local, String token) {
        String message;
        try {
            JSONArray[] cloud = readWorkingRows(token);
            JSONArray cloudProjects = cloud[0];
            JSONArray cloudTasks = cloud[1];
            JSONArray journal = cloud[2];
            String projects = comparePreviewRows(local.getJSONArray(0), cloudProjects, 1, new int[]{1, 2});
            String tasks = comparePreviewRows(local.getJSONArray(1), cloudTasks, 3,
                new int[]{1, 2, 3, 4, 5, 6, 7, 8, 12, 15});
            message = "Проекты\n" + projects + "\n\nЗадачи\n" + tasks
                + "\n\nСтрок в журнале операций: " + journal.length()
                + (journal.length() > 0 ? ". Их нужно разобрать перед записью." : "")
                + "\n\nЭто сравнение по ID. Изменения не применены.";
        } catch (HttpError error) {
            message = "Рабочая таблица вернула HTTP " + error.status
                + ". Проверь, что выбрана таблица «Декомпозитор».";
        } catch (IllegalArgumentException error) {
            message = error.getMessage();
        } catch (IOException | org.json.JSONException error) {
            message = "Не удалось прочитать рабочую таблицу для сравнения.";
        }
        String report = message;
        activity.runOnUiThread(() -> finish(report));
    }

    private JSONArray[] readWorkingRows(String token) throws IOException, org.json.JSONException {
        Uri endpoint = Uri.parse(API + SHEET_ID + "/values:batchGet").buildUpon()
            .appendQueryParameter("ranges", "'Проекты'!A:C")
            .appendQueryParameter("ranges", "'Задачи'!A:P")
            .appendQueryParameter("ranges", "'Журнал операций'!A:H")
            .appendQueryParameter("valueRenderOption", "UNFORMATTED_VALUE").build();
        JSONObject response = requestJson(endpoint.toString(), token, null);
        if (!SHEET_ID.equals(response.optString("spreadsheetId"))) {
            throw new IllegalArgumentException("Google вернул другую таблицу.");
        }
        JSONArray ranges = response.getJSONArray("valueRanges");
        return new JSONArray[]{
            workingProjectRows(ranges.getJSONObject(0)),
            checkedRows(ranges.getJSONObject(1), "ID задачи", 15, "ID проекта"),
            checkedRows(ranges.getJSONObject(2), "ID операции", 7, "Результат")
        };
    }

    private static JSONArray workingProjectRows(JSONObject range) throws org.json.JSONException {
        JSONArray projects = checkedRows(range, "ID проекта", 2, "Состояние");
        for (int i = 0; i < projects.length(); i++) {
            JSONArray project = projects.getJSONArray(i);
            String state = project.optString(2, "");
            if (state.isEmpty()) project.put(2, "Активен");
            else if (!("Активен".equals(state) || "На паузе".equals(state)
                || "В архиве".equals(state) || "Удалён".equals(state))) {
                throw new IllegalArgumentException("Неизвестное состояние проекта: " + project.optString(1));
            }
        }
        return projects;
    }

    private void confirmInitialUpload(String token) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        try {
            JSONArray snapshot = activity.workingPreviewRows();
            int projects = snapshot.getJSONArray(0).length();
            int tasks = snapshot.getJSONArray(1).length();
            if (projects == 0) {
                finish("На телефоне нет рабочих проектов для выгрузки.");
                return;
            }
            new AlertDialog.Builder(activity).setTitle("Первая выгрузка")
                .setMessage("В рабочую таблицу «Декомпозитор» будут записаны проекты (" + projects
                    + ") и задачи (" + tasks + "). Выгрузка начнётся только при пустых рабочих листах.")
                .setNegativeButton("Отмена", (dialog, button) -> busy = false)
                .setOnCancelListener(dialog -> busy = false)
                .setPositiveButton("Выгрузить", (dialog, button) ->
                    new Thread(() -> initialUpload(snapshot, token), "decomposer-initial-upload").start())
                .show();
        } catch (org.json.JSONException error) {
            finish("Не удалось подготовить рабочие проекты к выгрузке.");
        }
    }

    private void initialUpload(JSONArray snapshot, String token) {
        String message;
        try {
            JSONArray projects = snapshot.getJSONArray(0);
            JSONArray tasks = snapshot.getJSONArray(1);
            previewIndex(projects);
            previewIndex(tasks);
            JSONArray[] cloud = readWorkingRows(token);
            if (cloud[0].length() != 0 || cloud[1].length() != 0 || cloud[2].length() != 0) {
                throw new IllegalArgumentException("В рабочей таблице уже есть данные. Новая запись не выполнялась.");
            }
            JSONArray journal = new JSONArray();
            String timestamp = Instant.now().toString();
            for (int i = 0; i < tasks.length(); i++) {
                JSONArray task = tasks.getJSONArray(i);
                task.put(10, timestamp).put(11, 1).put(14, "Android");
                JSONObject fields = new JSONObject().put("treeId", task.getString(1))
                    .put("parentId", task.getString(2)).put("name", task.getString(3))
                    .put("comment", task.getString(4)).put("type", task.getString(5))
                    .put("status", task.getString(6)).put("order", task.getInt(7))
                    .put("projectId", task.getString(15));
                String id = task.getString(0);
                String operationId = java.util.UUID.nameUUIDFromBytes(("initial-upload:" + id)
                    .getBytes(StandardCharsets.UTF_8)).toString();
                journal.put(new JSONArray().put(operationId).put(id).put("Создание").put(0)
                    .put(fields.toString()).put(timestamp).put("Android").put("Применена"));
            }
            // A fixed metadata ID prevents overlapping first uploads from this app.
            JSONObject marker = new JSONObject().put("metadataId", 702215041)
                .put("metadataKey", "decomposer_initial_upload").put("metadataValue", "1")
                .put("location", new JSONObject().put("spreadsheet", true)).put("visibility", "DOCUMENT");
            JSONArray requests = new JSONArray().put(new JSONObject().put("createDeveloperMetadata",
                new JSONObject().put("developerMetadata", marker))).put(appendInitialRows(107, projects));
            if (tasks.length() > 0) {
                requests.put(appendInitialRows(101, tasks)).put(appendInitialRows(102, journal));
            }
            requestJson(API + SHEET_ID + ":batchUpdate", token, new JSONObject().put("requests", requests));
            JSONArray[] saved = readWorkingRows(token);
            boolean verified = sameById(projects, saved[0], 3) && sameById(tasks, saved[1], 16)
                && sameById(journal, saved[2], 8);
            message = verified ? "Первая выгрузка подтверждена. Проектов: " + projects.length()
                + ". Задач: " + tasks.length() + ". Записей в журнале: " + journal.length() + "."
                : "Google принял запись, но проверка выявила расхождение. Повторную выгрузку не запускай.";
        } catch (IllegalArgumentException error) {
            message = error.getMessage();
        } catch (IOException | org.json.JSONException error) {
            message = "Первую выгрузку не удалось подтвердить"
                + (error instanceof HttpError ? " (HTTP " + ((HttpError) error).status + ")" : "")
                + ". Сначала проверь данные через предпросмотр.";
        }
        String report = message;
        activity.runOnUiThread(() -> finish(report));
    }

    private void confirmWorkingUpdate(String token) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        try {
            JSONArray snapshot = activity.workingPreviewRows();
            java.util.Map<String, Integer> received = activity.receivedWorkingVersions();
            java.util.Set<String> deleted = activity.workingDeletedIds();
            new AlertDialog.Builder(activity).setTitle("Отправить изменения задач?")
                .setMessage("Приложение сверит версии и отправит правки, новые подзадачи, перемещения, удаления и восстановления.")
                .setNegativeButton("Отмена", (dialog, button) -> busy = false)
                .setOnCancelListener(dialog -> busy = false)
                .setPositiveButton("Отправить", (dialog, button) ->
                    new Thread(() -> updateWorkingTasks(snapshot, token, received, deleted, null), "decomposer-working-update").start())
                .show();
        } catch (org.json.JSONException error) {
            finish("Не удалось подготовить локальные задачи.");
        }
    }

    private static final String[] TASK_FIELDS = {
        "treeId", "parentId", "name", "comment", "type", "status", "order", "projectId", "progress"
    };
    private static final int[] TASK_COLUMNS = {1, 2, 3, 4, 5, 6, 7, 15, 8};

    private static JSONObject taskFields(JSONArray row) throws org.json.JSONException {
        JSONObject fields = new JSONObject();
        for (int i = 0; i < TASK_FIELDS.length; i++) {
            int column = TASK_COLUMNS[i];
            fields.put(TASK_FIELDS[i], column == 7 || column == 8 ? row.getInt(column) : row.optString(column, ""));
        }
        return fields;
    }

    private static JSONObject taskCellUpdate(int rowIndex, int columnIndex, JSONArray values)
        throws org.json.JSONException {
        JSONObject start = new JSONObject().put("sheetId", 101)
            .put("rowIndex", rowIndex).put("columnIndex", columnIndex);
        return new JSONObject().put("updateCells", new JSONObject().put("start", start)
            .put("rows", cellRows(new JSONArray().put(values))).put("fields", "userEnteredValue"));
    }

    private void updateWorkingTasks(JSONArray snapshot, String token, java.util.Map<String, Integer> received,
                                    java.util.Set<String> deleted, String pullSummary) {
        String message;
        boolean retry = false;
        try {
            JSONArray[] cloud = readWorkingRows(token);
            java.util.Map<String, JSONArray> local = previewIndex(snapshot.getJSONArray(1));
            java.util.Map<String, JSONArray> remote = previewIndex(cloud[1]);
            JSONArray localProjects = snapshot.getJSONArray(0);
            java.util.Map<String, JSONArray> projectIndex = previewIndex(localProjects);
            previewIndex(cloud[0]);
            previewIndex(cloud[2]);
            java.util.Map<String, JSONArray> latest = new java.util.HashMap<>();
            for (int i = 0; i < cloud[2].length(); i++) {
                JSONArray operation = cloud[2].getJSONArray(i);
                if (!"Применена".equals(operation.optString(7))
                    || !("Android".equals(operation.optString(6)) || "ChatGPT".equals(operation.optString(6)))
                    || !remote.containsKey(operation.optString(1))) {
                    throw new IllegalArgumentException("В журнале есть внешняя или необработанная операция. Запись остановлена.");
                }
                latest.put(operation.getString(1), operation);
            }
            JSONArray requests = new JSONArray();
            int projectChanges = queueProjectChanges(localProjects, cloud[0], requests);
            JSONArray journal = new JSONArray();
            java.util.Map<String, JSONArray> changedRows = new java.util.LinkedHashMap<>();
            int movedCount = 0;
            int deletedCount = 0;
            int restoredCount = 0;
            for (int i = 0; i < cloud[1].length(); i++) {
                JSONArray old = cloud[1].getJSONArray(i);
                String id = old.getString(0);
                JSONArray replacement = local.get(id);
                JSONArray previous = latest.get(id);
                int version = old.getInt(11);
                boolean wasDeleted = old.optBoolean(12, false);
                boolean shouldDelete = replacement == null;
                if (shouldDelete && !wasDeleted && !deleted.contains(id)) {
                    throw new IllegalArgumentException("На телефоне отсутствует задача из таблицы: " + old.optString(3));
                }
                if (shouldDelete && wasDeleted) continue;
                if (previous != null && "ChatGPT".equals(previous.optString(6))
                    && received.getOrDefault(id, 0) < version) {
                    throw new IllegalArgumentException("Сначала получи изменение из таблицы: " + old.optString(3));
                }
                if (previous == null || version != previous.optInt(3, -1) + 1
                    || !previous.optString(6).equals(old.optString(14))) {
                    throw new IllegalArgumentException("Конфликт версии: " + old.optString(3));
                }
                JSONObject recorded = new JSONObject(previous.getString(4));
                if (wasDeleted != recorded.optBoolean("deletedAfter", false)) {
                    throw new IllegalArgumentException("Признак удаления расходится с журналом: " + old.optString(3));
                }
                JSONObject expected = recorded.has("after") ? recorded.getJSONObject("after") : recorded;
                JSONObject before = taskFields(old);
                JSONObject after = shouldDelete ? before : taskFields(replacement);
                boolean changed = false;
                for (String field : TASK_FIELDS) {
                    if ((!field.equals("progress") || expected.has(field))
                        && !before.optString(field).equals(expected.optString(field))) {
                        throw new IllegalArgumentException("Задача изменена в таблице: " + old.optString(3));
                    }
                    changed |= !before.optString(field).equals(after.optString(field));
                }
                if (!changed && wasDeleted == shouldDelete) continue;
                boolean moved = !before.getString("parentId").equals(after.getString("parentId"))
                    || !before.getString("treeId").equals(after.getString("treeId"))
                    || !before.getString("projectId").equals(after.getString("projectId"))
                    || before.getInt("order") != after.getInt("order");
                String action;
                if (shouldDelete) { action = "Удаление"; deletedCount++; }
                else if (wasDeleted) { action = "Восстановление"; restoredCount++; }
                else if (moved) { action = "Перемещение"; movedCount++; }
                else action = "Редактирование";
                String timestamp = Instant.now().toString();
                java.util.UUID operationId = java.util.UUID.nameUUIDFromBytes(("task-update:" + id + ":" + version)
                    .getBytes(StandardCharsets.UTF_8));
                requests.put(workingOperationMarker(operationId));
                JSONArray next = new JSONArray((shouldDelete ? old : replacement).toString());
                next.put(9, old.optString(9, "")).put(10, timestamp).put(11, version + 1)
                    .put(12, shouldDelete).put(13, shouldDelete ? timestamp : "").put(14, "Android")
                    .put(15, shouldDelete ? old.optString(15, "") : replacement.optString(15, ""));
                JSONArray cells = new JSONArray();
                for (int column = 1; column < 16; column++) {
                    if (next.isNull(column)) cells.put("");
                    else cells.put(next.get(column));
                }
                requests.put(taskCellUpdate(i + 1, 1, cells));
                changedRows.put(id, next);
                journal.put(new JSONArray().put(operationId.toString()).put(id).put(action).put(version)
                    .put(new JSONObject().put("before", before).put("after", after)
                        .put("deletedBefore", wasDeleted).put("deletedAfter", shouldDelete).toString())
                    .put(timestamp).put("Android").put("Применена"));
            }
            JSONArray newTasks = new JSONArray();
            for (java.util.Map.Entry<String, JSONArray> entry : local.entrySet()) {
                String id = entry.getKey();
                if (remote.containsKey(id)) continue;
                JSONArray row = entry.getValue();
                String parentId = row.optString(2, "");
                JSONArray parent = local.get(parentId);
                if (parentId.isEmpty()) {
                    JSONArray project = projectIndex.get(row.optString(15));
                    if (!id.equals(row.optString(1)) || project == null || "Удалён".equals(project.optString(2))) {
                        throw new IllegalArgumentException("Новая корневая задача без проекта: " + row.optString(3));
                    }
                } else if (parent == null || "Постоянная".equals(parent.optString(5))
                    || !row.optString(1).equals(parent.optString(1))) {
                    throw new IllegalArgumentException("Не найден родитель новой подзадачи: " + row.optString(3));
                }
                java.util.UUID operationId = java.util.UUID.nameUUIDFromBytes(("task-create:" + id)
                    .getBytes(StandardCharsets.UTF_8));
                String timestamp = Instant.now().toString();
                JSONArray storedRow = new JSONArray(row.toString());
                storedRow.put(10, timestamp).put(11, 1).put(14, "Android");
                newTasks.put(storedRow);
                changedRows.put(id, storedRow);
                requests.put(workingOperationMarker(operationId));
                journal.put(new JSONArray().put(operationId.toString()).put(id).put("Создание").put(0)
                    .put(taskFields(storedRow).toString()).put(timestamp).put("Android").put("Применена"));
            }
            if (newTasks.length() > 0) requests.put(appendInitialRows(101, newTasks));
            if (requests.length() == 0) {
                rememberCloudProjects(cloud[0]);
                message = "Изменений задач для отправки нет.";
            } else {
                JSONArray[] latestCloud = readWorkingRows(token);
                if (!cloud[0].toString().equals(latestCloud[0].toString())
                    || !cloud[1].toString().equals(latestCloud[1].toString())
                    || !cloud[2].toString().equals(latestCloud[2].toString())) {
                    throw new IllegalArgumentException("Таблица изменилась до записи. Запусти синхронизацию ещё раз.");
                }
                if (journal.length() > 0) requests.put(appendInitialRows(102, journal));
                requestJson(API + SHEET_ID + ":batchUpdate", token, new JSONObject().put("requests", requests));
                JSONArray[] saved = readWorkingRows(token);
                java.util.Map<String, JSONArray> savedTasks = previewIndex(saved[1]);
                java.util.Map<String, JSONArray> savedJournal = previewIndex(saved[2]);
                int verified = 0;
                for (int i = 0; i < journal.length(); i++) {
                    JSONArray operation = journal.getJSONArray(i);
                    JSONArray stored = savedJournal.get(operation.getString(0));
                    JSONArray task = savedTasks.get(operation.getString(1));
                    JSONArray expected = changedRows.get(operation.getString(1));
                    if (stored != null && task != null && operation.getString(4).equals(stored.optString(4))
                        && task.optInt(11, -1) == operation.getInt(3) + 1
                        && expected.optBoolean(12) == task.optBoolean(12)
                        && taskFields(expected).toString().equals(taskFields(task).toString())) {
                        verified++;
                    }
                }
                boolean projectsVerified = sameById(localProjects, saved[0], 3);
                if (projectsVerified) rememberCloudProjects(saved[0]);
                message = verified == journal.length() && projectsVerified
                    ? "Отправка подтверждена. Изменено проектов: " + projectChanges + ". Добавлено задач: "
                    + newTasks.length() + ". Перемещено или переупорядочено: " + movedCount
                    + ". Удалено: " + deletedCount + ". Восстановлено: " + restoredCount
                    + ". Других правок: " + (verified - newTasks.length() - movedCount - deletedCount - restoredCount) + "."
                    : "Google принял запрос, но часть изменений не подтвердилась при перечитывании.";
            }
        } catch (IllegalArgumentException error) {
            message = error.getMessage();
        } catch (IOException | org.json.JSONException error) {
            retry = error instanceof IOException && !(error instanceof HttpError);
            message = "Отправку не удалось подтвердить"
                + (error instanceof HttpError ? " (HTTP " + ((HttpError) error).status + ")" : "")
                + ". Проверь подключение и повтори синхронизацию.";
        }
        String report = pullSummary == null ? message : pullSummary + "\n" + message;
        boolean retryOnConnection = retry;
        activity.runOnUiThread(() -> finishWorkingAttempt(report, retryOnConnection));
    }

    private void rememberCloudProjects(JSONArray projects) {
        connectionPreferences().edit().putString("project_baseline", projects.toString()).apply();
    }

    private int queueProjectChanges(JSONArray local, JSONArray cloud, JSONArray requests)
        throws org.json.JSONException {
        java.util.Map<String, JSONArray> cloudIndex = previewIndex(cloud);
        java.util.Map<String, JSONArray> localIndex = previewIndex(local);
        String remembered = connectionPreferences().getString("project_baseline", null);
        java.util.Map<String, JSONArray> baseline = remembered == null ? cloudIndex : previewIndex(new JSONArray(remembered));
        if (!localIndex.keySet().containsAll(cloudIndex.keySet())) {
            throw new IllegalArgumentException("На телефоне отсутствует проект из таблицы.");
        }
        int changed = 0;
        for (int i = 0; i < cloud.length(); i++) {
            JSONArray current = cloud.getJSONArray(i);
            String id = current.getString(0);
            JSONArray desired = localIndex.get(id);
            if (sameProject(current, desired)) continue;
            JSONArray before = baseline.get(id);
            if (before == null || !sameProject(before, current)) {
                throw new IllegalArgumentException("Проект изменился в таблице: " + current.optString(1));
            }
            JSONObject start = new JSONObject().put("sheetId", 107)
                .put("rowIndex", i + 1).put("columnIndex", 1);
            JSONArray row = new JSONArray().put(desired.getString(1)).put(desired.getString(2));
            requests.put(new JSONObject().put("updateCells", new JSONObject().put("start", start)
                .put("rows", cellRows(new JSONArray().put(row))).put("fields", "userEnteredValue")));
            changed++;
        }
        JSONArray additions = new JSONArray();
        for (java.util.Map.Entry<String, JSONArray> entry : localIndex.entrySet()) {
            if (cloudIndex.containsKey(entry.getKey())) continue;
            if (baseline.containsKey(entry.getKey())) {
                throw new IllegalArgumentException("Проект исчез из таблицы: " + entry.getValue().optString(1));
            }
            additions.put(entry.getValue());
        }
        if (additions.length() > 0) requests.put(appendInitialRows(107, additions));
        return changed + additions.length();
    }

    private static boolean sameProject(JSONArray first, JSONArray second) {
        return first.optString(1).equals(second.optString(1))
            && first.optString(2).equals(second.optString(2));
    }

    private static JSONObject workingOperationMarker(java.util.UUID operationId)
        throws org.json.JSONException {
        int markerId = (operationId.hashCode() & 0x3fffffff) + 1;
        JSONObject marker = new JSONObject().put("metadataId", markerId)
            .put("metadataKey", "decomposer_update").put("metadataValue", operationId.toString())
            .put("location", new JSONObject().put("spreadsheet", true)).put("visibility", "DOCUMENT");
        return new JSONObject().put("createDeveloperMetadata",
            new JSONObject().put("developerMetadata", marker));
    }

    // Materialize queued ChatGPT changes atomically before pulling them.
    private static boolean supportedNewTaskStatus(String status) {
        return "Не начата".equals(status) || "В работе".equals(status);
    }

    private JSONArray[] applyPendingOperations(String token, JSONArray[] data)
        throws IOException, org.json.JSONException {
        java.util.Map<String, JSONArray> tasks = previewIndex(data[1]);
        previewIndex(data[2]);
        JSONArray requests = new JSONArray();
        JSONArray added = new JSONArray();
        for (int i = 0; i < data[2].length(); i++) {
            JSONArray op = data[2].getJSONArray(i);
            if ("Применена".equals(op.optString(7))) continue;
            if (!"Ожидает".equals(op.optString(7)) || !"ChatGPT".equals(op.optString(6)))
                throw new IllegalArgumentException("Неизвестная операция в журнале.");
            String id = op.getString(1);
            java.util.UUID.fromString(id);
            JSONObject fields = new JSONObject(op.getString(4));
            JSONArray old = tasks.get(id);
            String timestamp = op.getString(5);
            if ("Создание".equals(op.optString(2))) {
                if (old != null || op.getInt(3) != 0)
                    throw new IllegalArgumentException("Конфликт создания задачи: " + id);
                String parentId = fields.getString("parentId");
                JSONArray parent = tasks.get(parentId);
                if (parent == null || parent.optBoolean(12) || !"Обычная".equals(parent.optString(5))
                    || !parent.getString(1).equals(fields.getString("treeId"))
                    || !fields.optString("projectId").isEmpty() || fields.getString("name").trim().isEmpty()
                    || !"Обычная".equals(fields.getString("type"))
                    || !supportedNewTaskStatus(fields.getString("status")))
                    throw new IllegalArgumentException("Некорректная новая подзадача: " + fields.optString("name"));
                int order = fields.getInt("order");
                for (JSONArray peer : tasks.values()) {
                    if (!peer.optBoolean(12) && parentId.equals(peer.optString(2)) && peer.optInt(7) == order)
                        throw new IllegalArgumentException("Конфликт порядка: " + fields.optString("name"));
                }
                JSONArray row = new JSONArray().put(id).put(fields.getString("treeId")).put(parentId)
                    .put(fields.getString("name")).put(fields.optString("comment",""))
                    .put("Обычная").put(fields.getString("status")).put(order).put(0).put(timestamp)
                    .put(timestamp).put(1).put(false).put("").put("ChatGPT").put("");
                added.put(row);
                tasks.put(id,row);
            } else if ("Редактирование".equals(op.optString(2))) {
                if (old == null || old.getInt(11) != op.getInt(3))
                    throw new IllegalArgumentException("Конфликт версии входящей операции: " + id);
                JSONObject before = fields.getJSONObject("before");
                JSONObject after = fields.getJSONObject("after");
                JSONObject actual = taskFields(old);
                for (String field : TASK_FIELDS) {
                    if (!actual.optString(field).equals(before.optString(field))
                        || (!"name".equals(field) && !"comment".equals(field)
                            && !before.optString(field).equals(after.optString(field))))
                        throw new IllegalArgumentException("Конфликт входящей правки: " + old.optString(3));
                }
                boolean deleting = fields.optBoolean("deletedAfter", false);
                if (old.optBoolean(12) != fields.optBoolean("deletedBefore", false)
                    || after.optString("name").trim().isEmpty())
                    throw new IllegalArgumentException("Конфликт состояния задачи: " + old.optString(3));
                if (deleting) {
                    for (JSONArray child : tasks.values())
                        if (!child.optBoolean(12) && id.equals(child.optString(2)))
                            throw new IllegalArgumentException("Сначала обработайте удаление дочерних задач.");
                }
                int rowIndex = -1;
                for (int j=0;j<data[1].length();j++)
                    if (id.equals(data[1].getJSONArray(j).optString(0))) { rowIndex=j+1; break; }
                if (rowIndex < 0) throw new IllegalArgumentException("Правка новой задачи требует отдельной синхронизации.");
                JSONArray next = new JSONArray(old.toString());
                next.put(3,after.getString("name")).put(4,after.getString("comment"))
                    .put(10,timestamp).put(11,op.getInt(3)+1).put(12,deleting)
                    .put(13,deleting ? timestamp : "").put(14,"ChatGPT");
                JSONArray cells = new JSONArray();
                for(int j=1;j<16;j++) cells.put(next.isNull(j)?"":next.get(j));
                requests.put(taskCellUpdate(rowIndex,1,cells));
                tasks.put(id,next);
            } else throw new IllegalArgumentException("Неподдерживаемая входящая операция: " + op.optString(2));
            requests.put(workingOperationMarker(java.util.UUID.fromString(op.getString(0))));
            requests.put(new JSONObject().put("updateCells",new JSONObject()
                .put("start",new JSONObject().put("sheetId",102).put("rowIndex",i+1).put("columnIndex",7))
                .put("rows",cellRows(new JSONArray().put(new JSONArray().put("Применена"))))
                .put("fields","userEnteredValue")));
        }
        if (requests.length()==0) return data;
        if (added.length()>0) requests.put(appendInitialRows(101,added));
        requestJson(API+SHEET_ID+":batchUpdate",token,new JSONObject().put("requests",requests));
        return readWorkingRows(token);
    }

    private void pullWorkingTasks(String token, java.util.Map<String, Integer> received) {
        try {
            JSONArray[] data = applyPendingOperations(token, readWorkingRows(token));
            java.util.Map<String, JSONArray> cloud = previewIndex(data[1]);
            previewIndex(data[2]);
            java.util.Map<String, java.util.List<JSONArray>> operations = new java.util.LinkedHashMap<>();
            java.util.Map<String, Integer> latestVersions = new java.util.HashMap<>();
            java.util.Map<String, JSONArray> creationOps = new java.util.LinkedHashMap<>();
            java.util.Map<String, JSONArray> deletions = new java.util.LinkedHashMap<>();
            for (int i = 0; i < data[2].length(); i++) {
                JSONArray op = data[2].getJSONArray(i);
                if (!"Применена".equals(op.optString(7))) continue;
                String id = op.getString(1);
                int version = op.getInt(3) + 1;
                latestVersions.merge(id, version, Math::max);
                if (!"ChatGPT".equals(op.optString(6)) || version <= received.getOrDefault(id, 0)) continue;
                if ("Создание".equals(op.optString(2)) && version == 1) {
                    if (creationOps.putIfAbsent(id, op) != null) {
                        throw new IllegalArgumentException("В журнале повторяется создание задачи.");
                    }
                    continue;
                }
                if ("Редактирование".equals(op.optString(2)) && new JSONObject(op.getString(4)).optBoolean("deletedAfter")) {
                    JSONArray row = cloud.get(id);
                    if (row != null && row.optBoolean(12) && row.optInt(11) == version) {
                        deletions.put(id, op);
                        creationOps.remove(id);
                        operations.remove(id);
                        continue;
                    }
                }
                if (!"Редактирование".equals(op.optString(2))) {
                    throw new IllegalArgumentException("Журнал содержит неподдерживаемое изменение структуры.");
                }
                operations.computeIfAbsent(id, ignored -> new java.util.ArrayList<>()).add(op);
            }
            for (java.util.Map.Entry<String, java.util.List<JSONArray>> entry : operations.entrySet()) {
                String id = entry.getKey();
                JSONArray task = cloud.get(id);
                java.util.List<JSONArray> history = entry.getValue();
                history.sort(java.util.Comparator.comparingInt(op -> op.optInt(3)));
                JSONObject last = null;
                int version = -1;
                for (JSONArray op : history) {
                    JSONObject change = new JSONObject(op.getString(4));
                    JSONObject before = change.getJSONObject("before");
                    JSONObject after = change.getJSONObject("after");
                    if (last != null && (version != op.getInt(3)
                        || !last.getString("name").equals(before.getString("name"))
                        || !last.getString("comment").equals(before.getString("comment")))) {
                        throw new IllegalArgumentException("В журнале нарушена цепочка версий задачи.");
                    }
                    if (after.getString("name").trim().isEmpty()) {
                        throw new IllegalArgumentException("В журнале есть пустое название задачи.");
                    }
                    for (String field : TASK_FIELDS) {
                        if (!"name".equals(field) && !"comment".equals(field)
                            && !before.getString(field).equals(after.getString(field))) {
                            throw new IllegalArgumentException("Для загрузки пока поддерживаются название и комментарий.");
                        }
                    }
                    last = after;
                    version = op.getInt(3) + 1;
                }
                if (task == null || task.optBoolean(12, true) || task.optInt(11, -1) != version
                    || latestVersions.getOrDefault(id, -1) != version || !"ChatGPT".equals(task.optString(14))) {
                    throw new IllegalArgumentException("Версия задачи в таблице не совпадает с журналом.");
                }
                JSONObject current = taskFields(task);
                for (String field : TASK_FIELDS) {
                    if (!current.getString(field).equals(last.getString(field))) {
                        throw new IllegalArgumentException("Строка задачи расходится с журналом: " + task.optString(3));
                    }
                }
            }
            java.util.List<JSONArray> creations = new java.util.ArrayList<>();
            for (java.util.Map.Entry<String, JSONArray> entry : creationOps.entrySet()) {
                String id = entry.getKey();
                JSONArray task = cloud.get(id);
                if (task == null || latestVersions.getOrDefault(id, 0) != 1
                    || task.optInt(11, -1) != 1 || task.optBoolean(12, true)
                    || !"ChatGPT".equals(task.optString(14)) || task.optString(2).isEmpty()
                    || task.optString(3).trim().isEmpty() || !task.optString(15, "").isEmpty()
                    || !"Обычная".equals(task.optString(5)) || !supportedNewTaskStatus(task.optString(6))
                    || task.optInt(8, -1) != 0) {
                    throw new IllegalArgumentException("Новая подзадача не совпадает с поддерживаемым форматом.");
                }
                JSONArray parent = cloud.get(task.getString(2));
                if (parent == null || parent.optBoolean(12, true) || !task.getString(1).equals(parent.optString(1))) {
                    throw new IllegalArgumentException("Родитель новой подзадачи отсутствует в дереве.");
                }
                JSONObject expected = new JSONObject(entry.getValue().getString(4));
                JSONObject actual = taskFields(task);
                for (String field : TASK_FIELDS) {
                    if ((!field.equals("progress") || expected.has(field)) && !actual.getString(field).equals(expected.getString(field))) {
                        throw new IllegalArgumentException("Новая подзадача расходится с журналом.");
                    }
                }
                creations.add(task);
            }
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                try {
                    applyingWorkingPull = true;
                    String summary;
                    try {
                        String deletionConflict = activity.applyExternalDeletions(deletions, cloud);
                        summary = deletionConflict == null ? activity.applyWorkingChanges(operations, cloud, creations) : deletionConflict;
                    } finally {
                        applyingWorkingPull = false;
                    }
                    if (!summary.contains("Конфликты:")) {
                        sendWorkingTasks(token, automatic ? null : summary);
                    } else {
                        finish(summary);
                    }
                } catch (org.json.JSONException error) {
                    finish("Не удалось разобрать правки из журнала.");
                }
            });
        } catch (IOException | org.json.JSONException | IllegalArgumentException error) {
            String message = error instanceof IllegalArgumentException ? error.getMessage()
                : "Не удалось прочитать изменения из рабочей таблицы.";
            boolean retry = error instanceof IOException && !(error instanceof HttpError);
            activity.runOnUiThread(() -> finishWorkingAttempt(message, retry));
        }
    }

    private void sendWorkingTasks(String token, String pullSummary) {
        try {
            JSONArray snapshot = activity.workingPreviewRows();
            java.util.Map<String, Integer> received = activity.receivedWorkingVersions();
            java.util.Set<String> deleted = activity.workingDeletedIds();
            new Thread(() -> updateWorkingTasks(snapshot, token, received, deleted, pullSummary),
                "decomposer-working-upload").start();
        } catch (org.json.JSONException error) {
            finish("Не удалось подготовить задачи для отправки.");
        }
    }

    private static JSONObject appendInitialRows(int sheetId, JSONArray rows) throws org.json.JSONException {
        return new JSONObject().put("appendCells", new JSONObject().put("sheetId", sheetId)
            .put("rows", cellRows(rows)).put("fields", "userEnteredValue"));
    }

    private static boolean sameById(JSONArray expected, JSONArray actual, int columns)
        throws org.json.JSONException {
        java.util.Map<String, JSONArray> index = previewIndex(actual);
        if (index.size() != expected.length()) return false;
        for (int i = 0; i < expected.length(); i++) {
            JSONArray row = expected.getJSONArray(i);
            JSONArray stored = index.get(row.getString(0));
            if (stored == null) return false;
            for (int j = 0; j < columns; j++) {
                if (!row.optString(j, "").equals(stored.optString(j, ""))) return false;
            }
        }
        return true;
    }

    private static JSONArray checkedRows(JSONObject range, String firstHeader, int lastIndex, String lastHeader)
        throws org.json.JSONException {
        JSONArray header = headers(range);
        if (!firstHeader.equals(header.optString(0)) || !lastHeader.equals(header.optString(lastIndex))) {
            throw new IllegalArgumentException("Заголовки рабочей таблицы не совпадают с ожидаемыми.");
        }
        JSONArray values = range.getJSONArray("values");
        JSONArray rows = new JSONArray();
        for (int i = 1; i < values.length(); i++) {
            JSONArray row = values.getJSONArray(i);
            boolean filled = false;
            for (int j = 0; j < row.length(); j++) filled |= !row.optString(j, "").isEmpty();
            if (!filled) {
                throw new IllegalArgumentException("В рабочем листе есть пустая строка между записями.");
            }
            rows.put(row);
        }
        return rows;
    }

    private static String comparePreviewRows(JSONArray localRows, JSONArray cloudRows, int title, int[] columns)
        throws org.json.JSONException {
        java.util.Map<String, JSONArray> cloud = previewIndex(cloudRows);
        java.util.Map<String, JSONArray> local = previewIndex(localRows);
        int localOnly = 0;
        int conflicts = 0;
        int same = 0;
        java.util.List<String> examples = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, JSONArray> entry : local.entrySet()) {
            JSONArray remote = cloud.remove(entry.getKey());
            if (remote == null) {
                localOnly++;
                continue;
            }
            JSONArray row = entry.getValue();
            boolean matches = true;
            for (int column : columns) {
                matches &= row.optString(column, "").equals(remote.optString(column, ""));
            }
            if (matches) same++;
            else {
                conflicts++;
                if (examples.size() < 5) examples.add(row.optString(title, entry.getKey()));
            }
        }
        return "Только на телефоне: " + localOnly + "\nТолько в таблице: " + cloud.size()
            + "\nСовпадают: " + same + "\nРазличаются при одинаковом ID: " + conflicts
            + (examples.isEmpty() ? "" : "\nПримеры: " + String.join(", ", examples));
    }

    private static java.util.Map<String, JSONArray> previewIndex(JSONArray rows)
        throws org.json.JSONException {
        java.util.Map<String, JSONArray> index = new java.util.LinkedHashMap<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONArray row = rows.getJSONArray(i);
            String key = row.optString(0, "");
            try {
                key = java.util.UUID.fromString(key).toString();
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("В данных есть строка без корректного UUID. Сравнение остановлено.");
            }
            if (index.putIfAbsent(key, row) != null) {
                throw new IllegalArgumentException("В данных есть повторяющийся ID. Сравнение остановлено.");
            }
        }
        return index;
    }

    private static JSONObject requestJson(String endpoint, String token, JSONObject payload)
        throws IOException, org.json.JSONException {
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(12000);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            if (payload != null) {
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(payload.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = connection.getResponseCode();
            if (status != 200) throw new HttpError(status);
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream body = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[2048];
                int count;
                while ((count = input.read(buffer)) != -1) body.write(buffer, 0, count);
                return new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static final class HttpError extends IOException {
        final int status;
        HttpError(int status) { this.status = status; }
    }

    private String authorizationError(Exception error) {
        return error instanceof ApiException
            ? "Не удалось получить доступ через Google. Код: " + ((ApiException) error).getStatusCode()
            : "Не удалось получить доступ через Google.";
    }

    private void finishWorkingAttempt(String message, boolean retry) {
        boolean retryAutomatically = retry && (automatic || action == Action.PULL_WORKING);
        finish(message);
        if (retryAutomatically) requestAutomaticSync(30000);
    }

    private void finish(String message) {
        boolean wasAutomatic = automatic;
        automatic = false;
        busy = false;
        pickerPending = false;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        schedulePending(1200);
        if (wasAutomatic) {
            boolean success = message.startsWith("Отправка подтверждена.")
                || message.equals("Изменений задач для отправки нет.");
            if (!success && foreground && !message.equals(lastAutomaticError)) {
                android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_LONG).show();
            }
            lastAutomaticError = success ? null : message;
            return;
        }
        new AlertDialog.Builder(activity)
            .setTitle(action == Action.PULL_WORKING ? "Синхронизация" : "Google Таблица").setMessage(message)
            .setPositiveButton("ОК", null).show();
    }
}
