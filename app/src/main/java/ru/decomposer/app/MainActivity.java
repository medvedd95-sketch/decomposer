package ru.decomposer.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

public final class MainActivity extends Activity {
    private final SheetsConnection sheetsConnection = new SheetsConnection(this);
    private static final int BACK = Color.rgb(8,10,14), CARD = Color.rgb(25,29,36), BLUE = Color.rgb(21,127,255), WHITE = Color.WHITE, GRAY = Color.rgb(148,155,167);
    private final ArrayList<Task> roots = new ArrayList<>();
    private final Map<String, Integer> locallyDeleted = new LinkedHashMap<>();
    private LinearLayout rows;
    private final ArrayDeque<String> undo=new ArrayDeque<>(), redo=new ArrayDeque<>();
    private static final String DEFAULT_PROJECT = "f1c7d679-643c-4b13-8878-f69c4fe03719";
    private final LinkedHashMap<String, String> projects = new LinkedHashMap<>();
    private String currentProject;
    private final Map<String, String> projectStates = new HashMap<>();
    private final Set<String> testProjects = new HashSet<>();
    private boolean archiveView;
    private static final String PROJECT_ACTIVE = "Активен";
    private static final String PROJECT_PAUSED = "На паузе";
    private static final String PROJECT_ARCHIVED = "В архиве";
    private static final String PROJECT_DELETED = "Удалён";

    private boolean projectWorkView;
    private Task active;
    private boolean workView=false;
    private long focusId=-1;
    @Override public void onBackPressed(){if(active!=null){active=null;render();}else if(currentProject!=null){currentProject=null;render();}else if(archiveView){archiveView=false;render();}else if(workView){workView=false;render();}else super.onBackPressed();}
    private long nextId = 1;
    private static class Task {
        long id; String name; String projectId=DEFAULT_PROJECT; String comment=""; String testSheetId=""; String exportedTaskId=""; String cloudTaskId=""; int receivedVersion;
        boolean done, working, waiting, permanent, paused, expanded = true; final ArrayList<Task> children = new ArrayList<>();
        Task(long id, String name) { this.id=id; this.name=name; }
    }
    @Override public void onCreate(Bundle b) { super.onCreate(b); sheetsConnection.restore(b); getWindow().setStatusBarColor(BACK); getWindow().setNavigationBarColor(BACK); load(); render(); }
    @Override protected void onResume() {
        super.onResume();
        sheetsConnection.onResume();
    }

    @Override protected void onPause() {
        sheetsConnection.onPause();
        super.onPause();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        sheetsConnection.save(state);
    }
    private int dp(float n) { return (int)(n*getResources().getDisplayMetrics().density+0.5f); }
    private GradientDrawable bg(int color, int radius) { GradientDrawable d=new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }
    private TextView text(String s, int size, int color) { TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL); return t; }
    private TextView taskName(Task t,int size,String commentMark,String suffix){
        boolean working=t.working&&!finished(t);
        String label=(t.waiting&&!finished(t)?"⏳ ":working?"▶ ":"")+t.name+(t.comment.isEmpty()?"":commentMark)+suffix;
        TextView v=text(label,size,WHITE);
        if(working&&!t.waiting){android.text.SpannableString span=new android.text.SpannableString(label);span.setSpan(new android.text.style.ForegroundColorSpan(0xff22c55e),0,1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);v.setText(span);}
        v.setSingleLine(true);v.setEllipsize(android.text.TextUtils.TruncateAt.END);return v;
    }
    private void render() {
        FrameLayout frame = new FrameLayout(this); frame.setBackgroundColor(BACK);
        LinearLayout page=new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout header=new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL); header.setPadding(dp(20),dp(12),dp(16),dp(12));
        if(active!=null && !roots.contains(active))active=null;
        if(active!=null || currentProject!=null || archiveView){TextView back=text("‹",32,WHITE);header.addView(back,new LinearLayout.LayoutParams(dp(40),dp(54)));back.setOnClickListener(v->onBackPressed());}
        TextView title=text(active!=null?active.name:currentProject==null?(archiveView?"Архив проектов":"Декомпозитор"):projects.get(currentProject),23,WHITE); title.setTypeface(null,Typeface.BOLD);header.addView(title,new LinearLayout.LayoutParams(0,dp(54),1));
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(historyArrow(false),new LinearLayout.LayoutParams(dp(48),dp(48)));header.addView(historyArrow(true),new LinearLayout.LayoutParams(dp(48),dp(48)));
        ImageButton sync = new ImageButton(this);
        sync.setBackgroundResource(android.R.drawable.list_selector_background);
        sync.setImageResource(R.drawable.ic_sync);
        sync.setScaleType(ImageView.ScaleType.CENTER);
        sync.setContentDescription("Синхронизировать с Google Таблицей");
        sync.setTooltipText("Синхронизация");
        sync.setOnClickListener(v -> sheetsConnection.syncNow());
        header.addView(sync, new LinearLayout.LayoutParams(dp(48), dp(48)));
        page.addView(header);
        List<Task> visibleRoots = currentProject == null ? activeProjectRoots() : projectRoots(currentProject);
        boolean showingWork = currentProject==null?workView:projectWorkView;
        if(active==null && (!archiveView || currentProject!=null)){LinearLayout tabs=new LinearLayout(this);tabs.setPadding(dp(14),0,dp(14),0);
        TextView tree=text("Дерево задач",16,showingWork?GRAY:BLUE), work=text("В работе ("+workCount(visibleRoots)+")",16,showingWork?BLUE:GRAY);
        for(TextView tab:new TextView[]{tree,work}){tab.setGravity(Gravity.CENTER);tabs.addView(tab,new LinearLayout.LayoutParams(0,dp(48),1));}
        tree.setOnClickListener(v->showWork(false));work.setOnClickListener(v->showWork(true));page.addView(tabs);}
        if (active == null && currentProject == null && !showingWork && !archiveView) {
            TextView sheetLink = text("Google Таблица", 14, BLUE);
            sheetLink.setPadding(dp(20), 0, dp(20), 0);
            sheetLink.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            page.addView(sheetLink, new LinearLayout.LayoutParams(-1, dp(48)));
            sheetLink.setOnClickListener(v -> sheetsConnection.connect());
        }
        ScrollView scroll=new ScrollView(this); scroll.setFillViewport(true);
        rows=new LinearLayout(this);rows.setPadding(dp(14),dp(8),dp(14),dp(84));rows.setOrientation(LinearLayout.VERTICAL);scroll.addView(rows,new FrameLayout.LayoutParams(-1,-2));
        page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));frame.addView(page);
        TextView fab=text("+",36,WHITE);fab.setGravity(Gravity.CENTER);fab.setBackground(bg(BLUE,50));FrameLayout.LayoutParams fp=new FrameLayout.LayoutParams(dp(60),dp(60),Gravity.BOTTOM|Gravity.RIGHT);fp.setMargins(0,0,dp(24),dp(24));frame.addView(fab,fp);fab.setOnClickListener(v->{if(active==null&&currentProject==null)editProject(null);else edit(active,null);});fab.setContentDescription(active==null&&currentProject==null?"Добавить проект":"Добавить задачу");if((active==null && showingWork)||(active!=null&&active.permanent)||(archiveView&&currentProject==null))fab.setVisibility(View.GONE);
        if(android.os.Build.VERSION.SDK_INT>=35) frame.setOnApplyWindowInsetsListener((v,insets)->{
            if(android.os.Build.VERSION.SDK_INT>=30){
                android.graphics.Insets safe=insets.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                v.setPadding(safe.left,safe.top,safe.right,safe.bottom);
            }
            return insets;
        });
        setContentView(frame);
        if(android.os.Build.VERSION.SDK_INT>=35) frame.requestApplyInsets();
        if (active != null) {
            addRow(active, 0);
        } else if (showingWork && workCount(visibleRoots) == 0) {
            rows.addView(text("Нет активных задач", 16, GRAY));
        } else if (currentProject != null) {
            for (Task root : visibleRoots) {
                if (showingWork) addWork(root, "", root);
                else addRow(root, 0);
            }
            if (visibleRoots.isEmpty()) rows.addView(text("Нажмите +, чтобы создать первую задачу", 16, GRAY));
        } else {
            for (Map.Entry<String, String> project : projects.entrySet()) {
                String state = projectState(project.getKey());
                if (PROJECT_DELETED.equals(state) || archiveView != PROJECT_ARCHIVED.equals(state)) continue;
                List<Task> projectTasks = projectRoots(project.getKey());
                if (showingWork && (!PROJECT_ACTIVE.equals(state) || workCount(projectTasks) == 0)) continue;
                if (showingWork) addProjectHeading(project.getKey(), project.getValue());
                else addProjectCard(project.getKey(), project.getValue(), projectTasks);
                for (Task root : projectTasks) {
                    if (showingWork) addWork(root, "", root);
                }
            }
            if (!showingWork) addArchiveLink();
            if (projects.isEmpty()) rows.addView(text("Нажмите +, чтобы создать проект", 16, GRAY));
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        sheetsConnection.onActivityResult(requestCode, resultCode, data);
    }

    void chooseExportProject(java.util.function.Consumer<String> selected) {
        String[] ids = projects.keySet().stream().filter(id -> !PROJECT_DELETED.equals(projectState(id))).toArray(String[]::new);
        if (ids.length == 0) {
            new AlertDialog.Builder(this).setMessage("Сначала создай проект.")
                .setPositiveButton("ОК", null).show();
            return;
        }
        String[] names = java.util.Arrays.stream(ids).map(projects::get).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle("Что выгрузить в тестовую таблицу?")
            .setItems(names, (dialog, index) -> selected.accept(ids[index]))
            .setNegativeButton("Отмена", null).show();
    }

    Map<String, Integer> receivedWorkingVersions() {
        Map<String, Integer> result = new HashMap<>(locallyDeleted);
        workingTasksById().forEach((id, task) -> result.put(id, task.receivedVersion));
        return result;
    }

    private Map<String, Task> workingTasksById() {
        Map<String, Task> result = new HashMap<>();
        for (Task root : roots) {
            if (!isWorkingProject(root.projectId, projects.get(root.projectId))) continue;
            ArrayDeque<Task> pending = new ArrayDeque<>();
            pending.add(root);
            while (!pending.isEmpty()) {
                Task task = pending.removeFirst();
                result.put(exportTaskId(root.projectId, task), task);
                pending.addAll(task.children);
            }
        }
        return result;
    }

    private boolean isWorkingProject(String id, String name) {
        return name != null && !"f6158423-63a9-4c54-8805-52f080b19cbb".equals(id)
            && !testProjects.contains(id) && !name.startsWith("Тестовый импорт: ");
    }

    String applyExternalDeletions(Map<String, JSONArray> deletions, Map<String, JSONArray> cloud)
        throws org.json.JSONException {
        Map<String, Task> local = workingTasksById();
        JSONArray rows = workingPreviewRows().getJSONArray(1);
        Map<String, JSONArray> localRows = new HashMap<>();
        for (int i=0;i<rows.length();i++) {
            JSONArray row=rows.getJSONArray(i);
            localRows.put(row.getString(0),row);
        }
        for (Map.Entry<String, JSONArray> entry : deletions.entrySet()) {
            String id=entry.getKey();
            Task task=local.get(id);
            if (task==null) {
                if (!locallyDeleted.containsKey(id))
                    return "Конфликты: отсутствует удаляемая задача " + cloud.get(id).optString(3);
                continue;
            }
            JSONObject before=new JSONObject(entry.getValue().getString(4)).getJSONObject("before");
            JSONArray row=localRows.get(id);
            String[] keys={"treeId","parentId","name","comment","type","status","order","projectId"};
            int[] cols={1,2,3,4,5,6,7,15};
            for(int j=0;j<keys.length;j++)
                if (!before.optString(keys[j]).equals(row.optString(cols[j])))
                    return "Конфликты: локально изменена удаляемая задача " + task.name;
            for (Task child:task.children) {
                String childId=null;
                for (Map.Entry<String, Task> pair : local.entrySet())
                    if (pair.getValue()==child) { childId=pair.getKey(); break; }
                if (!deletions.containsKey(childId))
                    return "Конфликты: у удаляемой задачи есть локальные подзадачи " + task.name;
            }
        }
        if (!deletions.isEmpty()) {
            remember();
            for (Map.Entry<String, JSONArray> entry : deletions.entrySet()) {
                Task task=local.get(entry.getKey());
                if(task!=null) {
                    if(active==task) active=null;
                    remove(task,roots);
                }
                locallyDeleted.put(entry.getKey(),entry.getValue().getInt(3)+1);
            }
            save();
            render();
        }
        return null;
    }

    String applyWorkingChanges(Map<String, List<JSONArray>> operations, Map<String, JSONArray> cloud,
                               List<JSONArray> creations)
        throws org.json.JSONException {
        Map<String, Task> local = workingTasksById();
        List<Runnable> staged = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        int count = 0;
        for (Map.Entry<String, List<JSONArray>> entry : operations.entrySet()) {
            String id = entry.getKey();
            Task task = local.get(id);
            JSONArray remote = cloud.get(id);
            String label = task == null ? remote == null ? id : remote.optString(3, id) : task.name;
            if (task == null || remote == null) {
                conflicts.add(label + " (задача отсутствует)");
                continue;
            }
            List<JSONArray> history = entry.getValue();
            history.sort(Comparator.comparingInt(op -> op.optInt(3)));
            String name = task.name;
            String comment = task.comment;
            int version = task.receivedVersion;
            boolean conflict = false;
            for (JSONArray operation : history) {
                int newVersion = operation.getInt(3) + 1;
                if (newVersion <= version) continue;
                JSONObject change = new JSONObject(operation.getString(4));
                JSONObject before = change.getJSONObject("before");
                JSONObject after = change.getJSONObject("after");
                String oldName = before.getString("name");
                String newName = after.getString("name");
                String oldComment = before.getString("comment");
                String newComment = after.getString("comment");
                if ((!oldName.equals(newName) && !name.equals(oldName) && !name.equals(newName))
                    || (!oldComment.equals(newComment) && !comment.equals(oldComment) && !comment.equals(newComment))) {
                    conflict = true;
                    break;
                }
                if (!oldName.equals(newName)) name = newName;
                if (!oldComment.equals(newComment)) comment = newComment;
                version = newVersion;
            }
            if (conflict) {
                conflicts.add(label);
                continue;
            }
            if (version == task.receivedVersion) continue;
            String nextName = name;
            String nextComment = comment;
            int nextVersion = version;
            if (!task.name.equals(nextName) || !task.comment.equals(nextComment)) count++;
            staged.add(() -> {
                task.name = nextName;
                task.comment = nextComment;
                task.receivedVersion = nextVersion;
            });
        }
        int created = 0;
        Map<Task, Integer> plannedChildren = new HashMap<>();
        Map<String, String> localTrees = new HashMap<>();
        JSONArray localRows = workingPreviewRows().getJSONArray(1);
        for (int i = 0; i < localRows.length(); i++) {
            JSONArray row = localRows.getJSONArray(i);
            localTrees.put(row.getString(0), row.getString(1));
        }
        creations.sort(Comparator.comparingInt(row -> row.optInt(7)));
        for (JSONArray row : creations) {
            String id = row.getString(0);
            String parentId = row.getString(2);
            if (local.containsKey(id)) continue;
            Task parent = local.get(parentId);
            Task tree = local.get(row.getString(1));
            String label = row.getString(3);
            int nextOrder = parent == null ? 0
                : plannedChildren.getOrDefault(parent, parent.children.size()) + 1;
            if (parent == null || tree == null || parent.permanent || row.getInt(7) != nextOrder
                || !row.getString(1).equals(localTrees.get(parentId))
                || !existingSiblingOrderMatches(parent, tree.projectId, parentId, cloud)) {
                conflicts.add(label + " (родитель или порядок подзадач изменился)");
                continue;
            }
            plannedChildren.put(parent, nextOrder);
            staged.add(() -> {
                Task child = new Task(nextId++, label);
                child.cloudTaskId = id;
                child.projectId = tree.projectId;
                child.comment = row.optString(4, "");
                child.working = "В работе".equals(row.optString(6));
                child.receivedVersion = 1;
                parent.children.add(child);
                parent.expanded = true;
                parent.done = false;
            });
            created++;
        }
        if (!staged.isEmpty()) {
            remember();
            staged.forEach(Runnable::run);
            save();
            render();
        }
        return "Добавлено подзадач: " + created + ". Обновлено задач: " + count + "."
            + (conflicts.isEmpty() ? "" : "\nКонфликты: " + String.join(", ", conflicts));
    }

    private boolean existingSiblingOrderMatches(Task parent, String projectId, String parentId,
                                                Map<String, JSONArray> cloud) {
        for (int i = 0; i < parent.children.size(); i++) {
            JSONArray row = cloud.get(exportTaskId(projectId, parent.children.get(i)));
            if (row == null || !parentId.equals(row.optString(2)) || row.optInt(7) != i + 1) return false;
        }
        return true;
    }

    JSONArray workingPreviewRows() throws org.json.JSONException {
        JSONArray projectRows = new JSONArray();
        JSONArray taskRows = new JSONArray();
        for (Map.Entry<String, String> project : projects.entrySet()) {
            String id = project.getKey();
            if (!isWorkingProject(id, project.getValue())) continue;
            JSONArray snapshot = exportProjectRows(id);
            projectRows.put(snapshot.getJSONArray(0).put(projectState(id)));
            JSONArray tasks = snapshot.getJSONArray(1);
            for (int i = 0; i < tasks.length(); i++) taskRows.put(tasks.getJSONArray(i));
        }
        return new JSONArray().put(projectRows).put(taskRows);
    }

    JSONArray exportProjectRows(String projectId) throws org.json.JSONException {
        String name = projects.get(projectId);
        if (name == null) throw new IllegalArgumentException("Проект уже недоступен.");
        JSONArray taskRows = new JSONArray();
        List<Task> projectTasks = projectRoots(projectId);
        for (int i = 0; i < projectTasks.size(); i++) {
            Task root = projectTasks.get(i);
            appendExportTask(taskRows, root, projectId, exportTaskId(projectId, root), "", i + 1);
        }
        return new JSONArray().put(new JSONArray().put(projectId).put(name)).put(taskRows);
    }

    private String exportTaskId(String projectId, Task task) {
        if (!task.cloudTaskId.isEmpty()) return task.cloudTaskId;
        return UUID.nameUUIDFromBytes((projectId + ":" + task.id)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    private void appendExportTask(JSONArray rows, Task task, String projectId,
                                  String treeId, String parentId, int order) {
        String id = exportTaskId(projectId, task);
        String status = finished(task) ? "Завершена" : task.paused ? "На паузе"
            : task.waiting ? "Ожидание" : task.working ? "В работе" : "Не начата";
        rows.put(new JSONArray().put(id).put(treeId).put(parentId).put(task.name)
            .put(task.comment).put(task.permanent ? "Постоянная" : "Обычная").put(status)
            .put(order).put(percent(task)).put("").put("").put("").put(false).put("")
            .put("Android: тест выгрузки").put(parentId.isEmpty() ? projectId : ""));
        for (int i = 0; i < task.children.size(); i++) {
            appendExportTask(rows, task.children.get(i), projectId, treeId, id, i + 1);
        }
    }

    void chooseTaskForStatusTest(java.util.function.Consumer<String> selected) {
        List<String> names = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (Task root : roots) {
            String project = projects.get(root.projectId);
            if (project == null || !project.startsWith("Тестовый импорт: ")) continue;
            collectStatusTestTasks(root, project, names, ids);
        }
        if (ids.isEmpty()) {
            new AlertDialog.Builder(this).setMessage(
                "Импортируй проект в этой версии и переведи обычную задачу без подзадач в статус «В работе».")
                .setPositiveButton("ОК", null).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Какую задачу отметить в таблице?")
            .setItems(names.toArray(new String[0]), (dialog, index) -> selected.accept(ids.get(index)))
            .setNegativeButton("Отмена", null).show();
    }

    private void collectStatusTestTasks(Task task, String path, List<String> names, List<String> ids) {
        if (!task.exportedTaskId.isEmpty() && task.working && !task.done
            && !task.permanent && task.children.isEmpty()) {
            ids.add(task.exportedTaskId);
            names.add(task.name + " (" + path + ")");
        }
        for (Task child : task.children) collectStatusTestTasks(child, task.name, names, ids);
    }

    String importExportedProject(JSONArray project, JSONArray rows) throws org.json.JSONException {
        String sourceId = UUID.fromString(project.getString(0)).toString();
        String name = project.getString(1);
        if (name.trim().isEmpty()) throw new IllegalArgumentException("Пустое название проекта.");
        String localProjectId = UUID.nameUUIDFromBytes(("test-import:" + sourceId)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        Map<String, JSONArray> byId = new LinkedHashMap<>();
        Map<String, List<JSONArray>> byParent = new HashMap<>();
        Map<String, Task> imported = new LinkedHashMap<>();
        long candidateId = nextId;
        for (int i = 0; i < rows.length(); i++) {
            JSONArray row = rows.getJSONArray(i);
            String key = row.getString(0);
            UUID.fromString(key);
            String parent = row.optString(2, "");
            String title = row.getString(3);
            String type = row.getString(5);
            String status = row.getString(6);
            if (title.trim().isEmpty() || row.optBoolean(12, true)
                || byId.putIfAbsent(key, row) != null
                || !("Обычная".equals(type) || "Постоянная".equals(type))) {
                throw new IllegalArgumentException("Некорректная строка задачи.");
            }
            Task task = new Task(candidateId++, title);
            task.projectId = localProjectId;
            task.exportedTaskId = key;
            task.comment = row.optString(4, "");
            task.permanent = "Постоянная".equals(type);
            switch (status) {
                case "Завершена": task.done = true; break;
                case "В работе": task.working = true; break;
                case "Ожидание": task.waiting = true; break;
                case "На паузе":
                    if (!task.permanent) throw new IllegalArgumentException("Некорректный статус.");
                    task.paused = true;
                    break;
                case "Не начата": break;
                default: throw new IllegalArgumentException("Неизвестный статус.");
            }
            imported.put(key, task);
            byParent.computeIfAbsent(parent, ignored -> new ArrayList<>()).add(row);
        }
        List<Task> newRoots = new ArrayList<>();
        for (Map.Entry<String, List<JSONArray>> entry : byParent.entrySet()) {
            String parentId = entry.getKey();
            Task parent = imported.get(parentId);
            if (!parentId.isEmpty() && (parent == null || parent.permanent)) {
                throw new IllegalArgumentException("Некорректная родительская задача.");
            }
            List<JSONArray> siblings = entry.getValue();
            siblings.sort(Comparator.comparingInt(row -> row.optInt(7, -1)));
            for (int i = 0; i < siblings.size(); i++) {
                JSONArray row = siblings.get(i);
                String id = row.getString(0);
                String tree = row.getString(1);
                if (row.getInt(7) != i + 1) throw new IllegalArgumentException("Некорректный порядок задач.");
                if (parent == null) {
                    if (!id.equals(tree) || !sourceId.equals(row.optString(15))) {
                        throw new IllegalArgumentException("Некорректная связь дерева с проектом.");
                    }
                    newRoots.add(imported.get(id));
                } else {
                    if (!tree.equals(byId.get(parentId).getString(1)) || !row.optString(15, "").isEmpty()) {
                        throw new IllegalArgumentException("Некорректная связь задачи с деревом.");
                    }
                    parent.children.add(imported.get(id));
                }
            }
        }
        ArrayDeque<Task> pending = new ArrayDeque<>(newRoots);
        int reachable = 0;
        while (!pending.isEmpty()) {
            Task task = pending.removeFirst();
            reachable++;
            pending.addAll(task.children);
        }
        if (reachable != imported.size()) throw new IllegalArgumentException("В дереве обнаружен цикл.");
        for (Map.Entry<String, Task> entry : imported.entrySet()) {
            if (percent(entry.getValue()) != byId.get(entry.getKey()).getInt(8)) {
                throw new IllegalArgumentException("Прогресс задачи не совпадает с выгрузкой.");
            }
        }
        remember();
        roots.removeIf(task -> localProjectId.equals(task.projectId));
        projects.put(localProjectId, "Тестовый импорт: " + name);
        testProjects.add(localProjectId);
        roots.addAll(newRoots);
        nextId = candidateId;
        save();
        active = null;
        currentProject = localProjectId;
        projectWorkView = false;
        render();
        return "Тестовый импорт завершён. Задач: " + imported.size();
    }

    String importTestTask(String projectId, String taskId, String name, String status) {
        Task existing = null;
        for (Task root : roots) {
            existing = findTestTask(root, taskId);
            if (existing == null) continue;
            if (!projectId.equals(root.projectId)) {
                return "Тестовая задача перенесена в другой проект. Изменение не применено.";
            }
            break;
        }
        if (existing == null || !existing.name.equals(name)) {
            remember();
            if (existing == null) {
                projects.putIfAbsent(projectId, "Тестовый проект");
                existing = new Task(nextId++, name);
                existing.projectId = projectId;
                existing.testSheetId = taskId;
                existing.done = "Завершена".equals(status);
                existing.working = "В работе".equals(status);
                existing.waiting = "Ожидание".equals(status);
                roots.add(existing);
            } else {
                existing.name = name;
            }
            save();
        }
        active = null;
        currentProject = projectId;
        projectWorkView = false;
        render();
        return "Название в дереве: " + name;
    }

    private Task findTestTask(Task task, String id) {
        if (id.equals(task.testSheetId)) return task;
        for (Task child : task.children) {
            Task match = findTestTask(child, id);
            if (match != null) return match;
        }
        return null;
    }
    private int permanentColor(Task t){return t.done?BLUE:t.working?0xff22c55e:(t.paused||t.waiting)?0xfffbbf24:GRAY;}
    private TextView taskRing(Task t){if(!t.permanent)return progressRing(percent(t));int color=permanentColor(t);TextView v=text("∞",30,color);v.setGravity(Gravity.CENTER);GradientDrawable d=bg(CARD,50);d.setStroke(dp(3),color);v.setBackground(d);return v;}
    private void permanentStatus(Task t,int status){remember();t.done=status==3;t.working=status==1;t.paused=status==2;t.waiting=status==4;save();render();}
    private void statusMenu(Task t){String[] labels={"Не начата","В работе","На паузе","Завершена","Ожидание"};int selected=t.done?3:t.working?1:t.paused?2:t.waiting?4:0;new AlertDialog.Builder(this).setTitle("Статус постоянной задачи").setSingleChoiceItems(labels,selected,(d,i)->{d.dismiss();if(i!=selected)permanentStatus(t,i);}).setNegativeButton("Отмена",null).show();}
    private void togglePermanent(Task t){if(!t.children.isEmpty())return;remember();t.permanent=!t.permanent;t.paused=false;save();render();}
    private TextView progressRing(int progress) {
        TextView ring=text(progress+"%",progress==100?12:14,WHITE);
        ring.setTypeface(null,Typeface.BOLD);ring.setGravity(Gravity.CENTER);
        ring.setBackground(new android.graphics.drawable.Drawable(){
            final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override public void draw(android.graphics.Canvas canvas){
                android.graphics.Rect b=getBounds();float w=dp(4), inset=w/2+dp(1);
                android.graphics.RectF oval=new android.graphics.RectF(b.left+inset,b.top+inset,b.right-inset,b.bottom-inset);
                paint.setStyle(android.graphics.Paint.Style.STROKE);paint.setStrokeWidth(w);paint.setColor(GRAY);
                canvas.drawOval(oval,paint);
                if(progress>0){paint.setColor(BLUE);canvas.drawArc(oval,-90,360f*progress/100f,false,paint);}
            }
            @Override public void setAlpha(int alpha){paint.setAlpha(alpha);}
            @Override public void setColorFilter(android.graphics.ColorFilter filter){paint.setColorFilter(filter);}
            @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
        });
        return ring;
    }
    private void showWork(boolean show) {
        if (currentProject == null) workView = show;
        else projectWorkView = show;
        render();
    }

    private List<Task> projectRoots(String projectId) {
        ArrayList<Task> result = new ArrayList<>();
        for (Task root : roots) if (projectId.equals(root.projectId)) result.add(root);
        return result;
    }

    private void openProject(String id) {
        currentProject = id;
        projectWorkView = !archiveView && workView;
        render();
    }

    private void addProjectCard(String id, String name, List<Task> tasks) {
        int total = 0;
        int done = 0;
        for (Task task : tasks) {
            total += leaves(task);
            done += completed(task);
        }
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(8), dp(7), dp(8), dp(7));
        GradientDrawable background = bg(CARD, 2);
        background.setStroke(dp(1), GRAY);
        card.setBackground(background);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, dp(67));
        cardParams.topMargin = dp(6);
        card.addView(progressRing(total == 0 ? 0 : (int) Math.round(100.0 * done / total)),
            new LinearLayout.LayoutParams(dp(47), dp(47)));
        TextView label = text(PROJECT_PAUSED.equals(projectState(id)) ? name + " · На паузе" : name, 16, WHITE);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(0, -1, 1);
        labelParams.setMargins(dp(12), 0, dp(4), 0);
        card.addView(label, labelParams);
        TextView count = text(done + "/" + total, 12, GRAY);
        count.setSingleLine(true);
        count.setContentDescription("Выполнено " + done + " из " + total);
        card.addView(count, new LinearLayout.LayoutParams(-2, -1));
        TextView arrow = text("›", 28, BLUE);
        arrow.setGravity(Gravity.CENTER);
        card.addView(arrow, new LinearLayout.LayoutParams(dp(32), -1));
        card.setOnClickListener(v -> openProject(id));
        card.setOnLongClickListener(v -> { projectMenu(id); return true; });
        rows.addView(card, cardParams);
    }

    private void addProjectHeading(String id, String name) {
        TextView heading = text(name + "   ›", 18, WHITE);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(dp(8), 0, dp(8), 0);
        rows.addView(heading, new LinearLayout.LayoutParams(-1, dp(48)));
        heading.setOnClickListener(v -> openProject(id));
        heading.setOnLongClickListener(v -> { projectMenu(id); return true; });
    }

    private String projectState(String id) {
        return projectStates.getOrDefault(id, PROJECT_ACTIVE);
    }

    private List<Task> activeProjectRoots() {
        List<Task> activeRoots = new ArrayList<>();
        for (Task root : roots) {
            if (PROJECT_ACTIVE.equals(projectState(root.projectId))) activeRoots.add(root);
        }
        return activeRoots;
    }

    private void addArchiveLink() {
        long count = projectStates.values().stream().filter(PROJECT_ARCHIVED::equals).count();
        if (archiveView) {
            if (count == 0) rows.addView(text("Архив пуст", 16, GRAY));
            return;
        }
        if (count == 0) return;
        TextView link = text("Архив проектов (" + count + ")", 16, BLUE);
        link.setPadding(dp(8), 0, dp(8), 0);
        rows.addView(link, new LinearLayout.LayoutParams(-1, dp(48)));
        link.setOnClickListener(v -> {
            archiveView = true;
            workView = false;
            render();
        });
    }

    private void projectMenu(String id) {
        String state = projectState(id);
        boolean archived = PROJECT_ARCHIVED.equals(state);
        boolean paused = PROJECT_PAUSED.equals(state);
        List<String> options = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        projectOption(options, actions, "Переименовать", () -> editProject(id));
        projectOption(options, actions, "Копировать проект", () -> copyProject(id));
        projectOption(options, actions, "Объединить с другим проектом", () -> chooseMergeDestination(id));
        if (!archived) {
            projectOption(options, actions, paused ? "Возобновить" : "Поставить на паузу",
                () -> changeProjectState(id, paused ? PROJECT_ACTIVE : PROJECT_PAUSED));
        }
        projectOption(options, actions, archived ? "Вернуть из архива" : "В архив",
            () -> changeProjectState(id, archived ? PROJECT_ACTIVE : PROJECT_ARCHIVED));
        projectOption(options, actions, "Удалить проект", () -> confirmRemoveProject(id));
        new AlertDialog.Builder(this).setTitle(projects.get(id))
            .setItems(options.toArray(new String[0]), (dialog, index) -> actions.get(index).run())
            .setNegativeButton("Отмена", null).show();
    }

    private void projectOption(List<String> labels, List<Runnable> actions, String label, Runnable action) {
        labels.add(label);
        actions.add(action);
    }

    private void changeProjectState(String id, String state) {
        remember();
        projectStates.put(id, state);
        save();
        render();
    }

    private void copyProject(String source) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(projects.get(source) + " (копия)");
        new AlertDialog.Builder(this).setTitle("Копировать проект").setView(input)
            .setNegativeButton("Отмена", null).setPositiveButton("Копировать", (dialog, button) -> {
                String name = input.getText().toString().trim();
                if (name.isEmpty()) return;
                remember();
                String id = UUID.randomUUID().toString();
                projects.put(id, name);
                if (!isWorkingProject(source, projects.get(source))) testProjects.add(id);
                for (Task root : projectRoots(source)) {
                    Task copy = copyTask(root, true);
                    copy.projectId = id;
                    roots.add(copy);
                }
                archiveView = false;
                currentProject = id;
                projectWorkView = false;
                save();
                render();
            }).show();
    }

    private void chooseMergeDestination(String source) {
        boolean working = isWorkingProject(source, projects.get(source));
        List<String> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, String> project : projects.entrySet()) {
            String id = project.getKey();
            if (id.equals(source) || PROJECT_DELETED.equals(projectState(id))
                || PROJECT_ARCHIVED.equals(projectState(id)) || isWorkingProject(id, project.getValue()) != working) continue;
            ids.add(id);
            names.add(project.getValue());
        }
        if (ids.isEmpty()) {
            new AlertDialog.Builder(this).setMessage("Нет доступного проекта для объединения.")
                .setPositiveButton("ОК", null).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("В какой проект перенести деревья?")
            .setItems(names.toArray(new String[0]), (dialog, index) -> confirmMerge(source, ids.get(index)))
            .setNegativeButton("Отмена", null).show();
    }

    private void confirmMerge(String source, String destination) {
        new AlertDialog.Builder(this).setTitle("Объединить проекты?")
            .setMessage("Деревья «" + projects.get(source) + "» будут перенесены в «"
                + projects.get(destination) + "». Исходная карточка исчезнет.")
            .setNegativeButton("Отмена", null).setPositiveButton("Объединить", (dialog, button) -> {
                remember();
                List<Task> moving = projectRoots(source);
                roots.removeAll(moving);
                for (Task root : moving) {
                    preserveBranchIds(root, source);
                    root.projectId = destination;
                    roots.add(root);
                }
                projectStates.put(source, PROJECT_DELETED);
                archiveView = false;
                currentProject = destination;
                projectWorkView = false;
                save();
                render();
            }).show();
    }

    private void confirmRemoveProject(String id) {
        new AlertDialog.Builder(this).setTitle("Удалить проект?")
            .setMessage("Проект «" + projects.get(id)
                + "» и его задачи будут удалены. Удаление можно отменить стрелкой.")
            .setNegativeButton("Отмена", null).setPositiveButton("Удалить", (dialog, button) -> {
                try {
                    if (!getPreferences(Context.MODE_PRIVATE).edit()
                        .putString("project_delete_backup", snapshot()).commit()) {
                        throw new IllegalStateException("backup");
                    }
                } catch (Exception error) {
                    Toast.makeText(this, "Не удалось создать резервную копию проекта.", Toast.LENGTH_LONG).show();
                    return;
                }
                remember();
                List<Task> removed = projectRoots(id);
                if (isWorkingProject(id, projects.get(id))) {
                    for (Task root : removed) recordDeletedBranch(root, id);
                }
                roots.removeAll(removed);
                projectStates.put(id, PROJECT_DELETED);
                if (id.equals(currentProject)) currentProject = null;
                save();
                render();
            }).show();
    }

    private void editProject(String id) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("Название проекта");
        if (id != null) input.setText(projects.get(id));
        new AlertDialog.Builder(this).setTitle(id == null ? "Новый проект" : "Название проекта")
            .setView(input).setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить", (dialog, button) -> {
                String name = input.getText().toString().trim();
                if (name.isEmpty() || name.equals(projects.get(id))) return;
                remember();
                String key = id == null ? UUID.randomUUID().toString() : id;
                if (id != null && !isWorkingProject(id, projects.get(id))) testProjects.add(id);
                projects.put(key, name);
                if (id == null) {
                    currentProject = key;
                    projectWorkView = false;
                }
                save();
                render();
            }).show();
    }

    private int visibleDepth(Task t){int n=0;if(t.expanded)for(Task c:t.children)n=Math.max(n,1+visibleDepth(c));return n;}
    private void addRow(Task t,int depth){addRow(t,depth,new ArrayList<Boolean>());}
    private int treeIndent(int depth){int available=(int)(getResources().getDisplayMetrics().widthPixels/getResources().getDisplayMetrics().density);return Math.min(depth*32,Math.max(0,available-220));}
    private void addRow(Task t,int depth,List<Boolean> continuations) {
        final int indent=treeIndent(depth);
        LinearLayout card=new LinearLayout(this); card.setGravity(Gravity.CENTER_VERTICAL);card.setPadding(dp(8),dp(7),dp(8),dp(7));card.setBackground(bg(CARD,18));
        LinearLayout.LayoutParams cardLp=new LinearLayout.LayoutParams(-1,dp(depth==0?67:60));cardLp.setMargins(dp(indent),dp(6),0,0);
        int progress=percent(t);
        TextView ring=taskRing(t);card.addView(ring,new LinearLayout.LayoutParams(dp(47),dp(47)));
        TextView name=taskName(t,16,"  ▤","");name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.END);name.setEllipsize(android.text.TextUtils.TruncateAt.END); LinearLayout.LayoutParams np=new LinearLayout.LayoutParams(0,-1,1);np.setMargins(dp(12),0,dp(4),0);card.addView(name,np);
        if(!t.children.isEmpty()){TextView count=text(completed(t)+"/"+leaves(t),12,GRAY);card.addView(count);TextView arrow=text(t.expanded?"⌄":"›",25,t.expanded?0xfffbbf24:WHITE);arrow.setGravity(Gravity.CENTER);card.addView(arrow,new LinearLayout.LayoutParams(dp(32),-1));arrow.setOnClickListener(v->{t.expanded=!t.expanded;save();render();});}
        else if(t.permanent){TextView status=text(t.done?"✓":t.working?"▶":t.paused?"Ⅱ":"○",22,permanentColor(t));status.setGravity(Gravity.CENTER);card.addView(status,new LinearLayout.LayoutParams(dp(40),-1));status.setOnClickListener(v->statusMenu(t));}
        else {CheckBox box=new CheckBox(this);box.setButtonTintList(android.content.res.ColorStateList.valueOf(BLUE));box.setChecked(t.done);card.addView(box);box.setOnCheckedChangeListener((button,checked)->{remember();t.done=checked;save();render();});}
        FrameLayout row=new FrameLayout(this);
        row.addView(new View(this){
            final android.graphics.Paint p=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(android.graphics.Canvas c){super.onDraw(c);p.setColor(GRAY);p.setStrokeWidth(dp(1.5f));p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                float mid=dp(6+(depth==0?67:60)/2f);
                for(int i=0;i<depth;i++){float x=dp((treeIndent(i)+treeIndent(i+1))/2f);boolean last=i==depth-1;if(last){c.drawLine(x,0,x,mid,p);c.drawLine(x,mid,dp(indent+3),mid,p);if(continuations.get(i))c.drawLine(x,mid,x,getHeight(),p);}else if(continuations.get(i))c.drawLine(x,0,x,getHeight(),p);}
            }
        },new FrameLayout.LayoutParams(-1,-1));
        FrameLayout.LayoutParams cp=new FrameLayout.LayoutParams(-1,cardLp.height);cp.setMargins(dp(indent),dp(6),0,0);row.addView(card,cp);
        if(t.expanded&&!t.children.isEmpty()){View stem=new View(this);stem.setBackgroundColor(GRAY);FrameLayout.LayoutParams sp=new FrameLayout.LayoutParams(dp(1.5f),dp(6),Gravity.BOTTOM|Gravity.LEFT);sp.leftMargin=dp(indent+Math.max(0,(treeIndent(depth+1)-indent)/2));row.addView(stem,sp);}
        rows.addView(row,new LinearLayout.LayoutParams(-1,dp((depth==0?67:60)+12)));if(t.id==focusId){focusId=-1;card.post(()->card.requestRectangleOnScreen(new android.graphics.Rect(0,0,card.getWidth(),card.getHeight()),true));}
        name.setOnClickListener(v->options(t));ring.setOnClickListener(v->options(t));card.setOnLongClickListener(v->{options(t);return true;});
        if(t.expanded)for(int i=0;i<t.children.size();i++){ArrayList<Boolean> next=new ArrayList<>(continuations);next.add(i<t.children.size()-1);addRow(t.children.get(i),depth+1,next);}
    }
    private int leaves(Task t){if(t.children.isEmpty())return 1;int n=0;for(Task c:t.children)n+=leaves(c);return n;}
    private int completed(Task t){if(t.children.isEmpty())return (t.done||(t.permanent&&(t.working||t.waiting)))?1:0;int n=0;for(Task c:t.children)n+=completed(c);return n;}
    private double exactPercent(Task t){if(t.children.isEmpty())return t.done?100.0:0.0;double sum=0;for(Task c:t.children)sum+=exactPercent(c);return sum/t.children.size();}
    private int percent(Task t){return (int)Math.round(100.0*completed(t)/leaves(t));}
    private boolean finished(Task t){return t.permanent?t.done:completed(t)==leaves(t);}
    private boolean isInWorkList(Task task) {
        return (task.working || task.waiting) && !finished(task);
    }
    private int workCount(List<Task> list){int n=0;for(Task t:list){if(isInWorkList(t))n++;n+=workCount(t.children);}return n;}
    private void clearFinished(Task t){if(finished(t)){t.working=false;t.waiting=false;}for(Task c:t.children)clearFinished(c);}
    private boolean expandPath(Task t,Task target){if(t==target)return true;for(Task c:t.children)if(expandPath(c,target)){t.expanded=true;return true;}return false;}
    private void workAction(LinearLayout card,String label,Runnable action){TextView b=text(label,14,BLUE);b.setPadding(dp(8),dp(10),dp(8),dp(10));card.addView(b);b.setOnClickListener(v->action.run());}
    private void addWork(Task t,String path,Task root){
        if(isInWorkList(t)){
            LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);card.setPadding(dp(12),dp(10),dp(12),dp(10));card.setBackground(bg(CARD,18));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(0,dp(8),0,0);rows.addView(card,lp);
            LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);top.addView(taskRing(t),new LinearLayout.LayoutParams(dp(47),dp(47)));TextView name=taskName(t,16,"","");name.setPadding(dp(12),0,0,0);top.addView(name,new LinearLayout.LayoutParams(0,-2,1));card.addView(top);
            card.addView(text(path.isEmpty()?"Проект":path,12,GRAY));
            if(!t.permanent)workAction(card,"+ Добавить подзадачу",()->edit(t,null));
            workAction(card,"Комментарий / пояснение",()->edit(null,t));
            workAction(card,"Открыть в дереве",()->{active=root;expandPath(root,t);focusId=t.id;save();render();});
            if(t.permanent)workAction(card,"Завершить",()->permanentStatus(t,3));else if(t.children.isEmpty())workAction(card,"Завершить",()->{remember();t.done=true;save();render();});
            workAction(card,t.waiting?"Вернуть в работу":"Ожидание",()->setWaiting(t,!t.waiting));
            if(t.permanent)workAction(card,"Приостановить",()->permanentStatus(t,2));else workAction(card,"Убрать из работы",()->{remember();t.working=false;t.waiting=false;save();render();});
            for(Task c:t.children)workChild(card,c,0);
        }
        for(Task c:t.children)addWork(c,path.isEmpty()?t.name:path+" → "+t.name,root);
    }
    private void workChild(LinearLayout card,Task t,int depth){LinearLayout line=new LinearLayout(this);line.setGravity(Gravity.CENTER_VERTICAL);line.setPadding(dp(Math.min(depth,6)*12),0,0,0);TextView name=taskName(t,14," ▤",t.permanent?" · ∞":" · "+percent(t)+"%");line.addView(name,new LinearLayout.LayoutParams(0,dp(44),1));name.setOnClickListener(v->options(t));if(t.permanent){TextView status=text(t.done?"✓":t.working?"▶":t.paused?"Ⅱ":"○",20,permanentColor(t));line.addView(status,new LinearLayout.LayoutParams(dp(40),dp(44)));status.setOnClickListener(v->statusMenu(t));}else if(t.children.isEmpty()){CheckBox cb=new CheckBox(this);cb.setButtonTintList(android.content.res.ColorStateList.valueOf(BLUE));cb.setChecked(t.done);line.addView(cb);cb.setOnCheckedChangeListener((b,c)->{remember();t.done=c;save();render();});}card.addView(line);for(Task c:t.children)workChild(card,c,depth+1);}
    private void setWaiting(Task task, boolean waiting) {
        if (finished(task)) return;
        remember();
        task.waiting = waiting;
        task.working = !waiting;
        task.paused = false;
        save();
        render();
    }

    private void options(Task t){
        String[] labels={"Добавить подзадачу","Редактировать / комментарий",t.permanent?"Изменить статус":(t.working||t.waiting)?"Убрать из работы":"Взять в работу","Дублировать","Переместить","Удалить",t.permanent?"Сделать обычной":"Сделать постоянной",t.waiting?"Вернуть в работу":"Ожидание"};
        String[] symbols={"+","✎",t.working?"Ⅱ":"▶","▢","✥","","∞",t.waiting?"▶":"⏳"};
        int[] colors={0xff4ade80,0xfffbbf24,0xff22c55e,BLUE,0xffc084fc,0xffff4545,0xff22c55e,0xfffbbf24};
        LinearLayout menu=new LinearLayout(this);menu.setOrientation(LinearLayout.VERTICAL);menu.setPadding(dp(16),dp(8),dp(16),dp(12));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(t.name).setView(menu).create();
        for(int i=0;i<labels.length;i++){final int action=i;if(action==0&&t.permanent||action==6&&!t.children.isEmpty()||action==7&&(t.permanent||finished(t)))continue;LinearLayout line=new LinearLayout(this);line.setGravity(Gravity.CENTER_VERTICAL);
            View icon=new View(this){final android.graphics.Paint p=new android.graphics.Paint(3);
                @Override protected void onDraw(android.graphics.Canvas c){c.save();c.translate(getWidth()/2f,getHeight()/2f);c.scale(dp(22)/24f,dp(22)/24f);p.setColor(colors[action]);p.setStrokeWidth(1.8f);p.setStrokeCap(android.graphics.Paint.Cap.ROUND);p.setStrokeJoin(android.graphics.Paint.Join.ROUND);p.setStyle(android.graphics.Paint.Style.STROKE);
                    if(action==3){c.drawRoundRect(-9,-4,4,9,3,3,p);c.drawLine(-4,-7,-4,-9,p);c.drawRoundRect(-4,-10,9,3,3,3,p);}
                    else if(action==5){c.drawLine(-9,-6,9,-6,p);c.drawLine(-3,-9,3,-9,p);c.drawLine(-3,-9,-3,-6,p);c.drawLine(3,-9,3,-6,p);c.drawRoundRect(-7,-6,7,10,2,2,p);c.drawLine(-2,-2,-2,6,p);c.drawLine(2,-2,2,6,p);}
                    else{p.setStyle(android.graphics.Paint.Style.FILL);p.setTextSize(24);p.setTextAlign(android.graphics.Paint.Align.CENTER);c.drawText(symbols[action],0,-(p.ascent()+p.descent())/2,p);}c.restore();}
            };line.addView(icon,new LinearLayout.LayoutParams(dp(36),dp(48)));TextView label=text(labels[i],16,WHITE);line.addView(label,new LinearLayout.LayoutParams(0,dp(52),1));menu.addView(line);
            line.setOnClickListener(v->{dialog.dismiss();switch(action){case 0:edit(t,null);break;case 1:edit(null,t);break;case 2:if(t.permanent){statusMenu(t);break;}if(!t.working&&finished(t)){Toast.makeText(this,"Задача уже выполнена",Toast.LENGTH_SHORT).show();return;}remember();t.working=!(t.working||t.waiting);t.waiting=false;save();render();break;case 3:duplicate(t);break;case 4:move(t);break;case 5:delete(t);break;case 6:togglePermanent(t);break;case 7:setWaiting(t,!t.waiting);break;}});
        }dialog.show();
    }
    private void edit(Task parent,Task editing){if(parent!=null&&parent.permanent)return;EditText input=new EditText(this);input.setSingleLine(false);input.setTextColor(WHITE);input.setHintTextColor(GRAY);input.setHint("Название задачи");if(editing!=null)input.setText(editing.name);
        LinearLayout wrap=new LinearLayout(this);wrap.setOrientation(LinearLayout.VERTICAL);wrap.setPadding(dp(20),0,dp(20),0);wrap.addView(input,new LinearLayout.LayoutParams(-1,-2));
        EditText comment=new EditText(this);comment.setTextColor(WHITE);comment.setHintTextColor(GRAY);comment.setHint("Комментарий / пояснение");comment.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);comment.setMinLines(3);comment.setMaxLines(7);comment.setGravity(Gravity.TOP);if(editing!=null)comment.setText(editing.comment);wrap.addView(comment,new LinearLayout.LayoutParams(-1,-2));
        new AlertDialog.Builder(this).setTitle(editing!=null?"Редактирование задачи":"Новая задача").setView(wrap).setNegativeButton("Отмена",null).setPositiveButton("Сохранить",(d,w)->{String s=input.getText().toString().trim();if(s.isEmpty())return;if(editing!=null&&editing.name.equals(s)&&editing.comment.equals(comment.getText().toString()))return;remember();if(editing!=null){editing.name=s;editing.comment=comment.getText().toString();}else{Task n=new Task(nextId++,s);n.cloudTaskId=UUID.randomUUID().toString();n.comment=comment.getText().toString();if(parent==null){n.projectId=currentProject;roots.add(n);}else{parent.children.add(n);parent.expanded=true;parent.done=false;}}save();render();}).show(); }
    Set<String> workingDeletedIds() {
        return new LinkedHashSet<>(locallyDeleted.keySet());
    }

    private void markLocalDeletion(Task task) {
        for (Task root : roots) {
            if (isWorkingProject(root.projectId, projects.get(root.projectId)) && contains(root, task)) {
                recordDeletedBranch(task, root.projectId);
                return;
            }
        }
    }

    private void recordDeletedBranch(Task task, String projectId) {
        locallyDeleted.put(exportTaskId(projectId, task), task.receivedVersion);
        for (Task child : task.children) recordDeletedBranch(child, projectId);
    }

    private void preserveBranchIds(Task task, String projectId) {
        if (task.cloudTaskId.isEmpty()) task.cloudTaskId = exportTaskId(projectId, task);
        for (Task child : task.children) preserveBranchIds(child, projectId);
    }

    private void delete(Task t){AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Вы точно хотите удалить задачу?").setMessage(t.name+"\n\nЗадача и все её подзадачи будут удалены.").setNegativeButton("Нет",null).setPositiveButton("Да",(x,w)->{remember();markLocalDeletion(t);remove(t,roots);save();render();}).create();dialog.show();dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(0xff22c55e);dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xffff4545);}
    private boolean remove(Task t,List<Task> list){if(list.remove(t))return true;for(Task c:list)if(remove(t,c.children))return true;return false;}
    private boolean contains(Task a,Task b){if(a==b)return true;for(Task x:a.children)if(contains(x,b))return true;return false;}
    private void move(Task task) {
        Task sourceRoot = null;
        for (Task root : roots) if (contains(root, task)) { sourceRoot = root; break; }
        if (sourceRoot == null) return;
        String sourceProject = sourceRoot.projectId;
        ArrayList<Task> parents = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        ArrayList<String> destinations = new ArrayList<>();
        for (Map.Entry<String, String> project : projects.entrySet()) {
            if (PROJECT_DELETED.equals(projectState(project.getKey()))
                || PROJECT_ARCHIVED.equals(projectState(project.getKey()))
                || isWorkingProject(sourceProject, projects.get(sourceProject))
                    != isWorkingProject(project.getKey(), project.getValue())) continue;
            if (task != sourceRoot || !project.getKey().equals(sourceProject)) {
                parents.add(null);
                labels.add("В корень проекта «" + project.getValue() + "»");
                destinations.add(project.getKey());
            }
            int firstParent = parents.size();
            collect(projectRoots(project.getKey()), parents, labels, task, 1);
            for (int i = firstParent; i < parents.size(); i++) {
                destinations.add(project.getKey());
                labels.set(i, project.getValue() + " › " + labels.get(i).trim());
            }
        }
        new AlertDialog.Builder(this).setTitle("Переместить в...")
            .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                Task parent = parents.get(index);
                remember();
                preserveBranchIds(task, sourceProject);
                remove(task, roots);
                if (parent == null) {
                    task.projectId = destinations.get(index);
                    roots.add(task);
                } else {
                    parent.children.add(task);
                    parent.expanded = true;
                    parent.done = false;
                }
                save();
                render();
            }).show();
    }
    private void collect(List<Task> list,List<Task> out,List<String> names,Task moving,int depth){for(Task t:list){if(contains(moving,t)||t.permanent)continue;out.add(t);StringBuilder indent=new StringBuilder();for(int n=0;n<Math.min(8,depth);n++)indent.append("  ");names.add(indent.toString()+t.name);collect(t.children,out,names,moving,depth+1);}}
    private JSONObject toJson(Task t)throws Exception{JSONObject o=new JSONObject();o.put("id",t.id);o.put("projectId",t.projectId);if(!t.cloudTaskId.isEmpty())o.put("cloudTaskId",t.cloudTaskId);if(t.receivedVersion>0)o.put("receivedVersion",t.receivedVersion);if(!t.exportedTaskId.isEmpty())o.put("exportedTaskId",t.exportedTaskId);if(!t.testSheetId.isEmpty())o.put("testSheetId",t.testSheetId);o.put("name",t.name);o.put("comment",t.comment);o.put("done",t.done);o.put("working",t.working);o.put("waiting",t.waiting);o.put("permanent",t.permanent);o.put("paused",t.paused);o.put("expanded",t.expanded);JSONArray a=new JSONArray();for(Task c:t.children)a.put(toJson(c));o.put("children",a);return o;}
    private Task fromJson(JSONObject o)throws Exception{Task t=new Task(o.getLong("id"),o.getString("name"));t.projectId=o.optString("projectId",DEFAULT_PROJECT);t.cloudTaskId=o.optString("cloudTaskId","");t.receivedVersion=o.optInt("receivedVersion",0);t.exportedTaskId=o.optString("exportedTaskId","");t.testSheetId=o.optString("testSheetId","");t.comment=o.optString("comment","");t.done=o.optBoolean("done");t.working=o.optBoolean("working",false);t.waiting=o.optBoolean("waiting",false);t.permanent=o.optBoolean("permanent",false);t.paused=o.optBoolean("paused",false);t.expanded=o.optBoolean("expanded",true);nextId=Math.max(nextId,t.id+1);JSONArray a=o.optJSONArray("children");if(a!=null)for(int i=0;i<a.length();i++)t.children.add(fromJson(a.getJSONObject(i)));return t;}
    private View historyArrow(boolean forward){
        boolean enabled=!(forward?redo:undo).isEmpty();
        View v=new View(this){
            final android.graphics.Paint p=new android.graphics.Paint(3);
            @Override protected void onDraw(android.graphics.Canvas c){
                c.save();c.translate(getWidth()/2f,getHeight()/2f);c.scale(forward?-dp(18)/20f:dp(18)/20f,dp(18)/20f);
                p.setColor(enabled?WHITE:Color.rgb(65,70,78));p.setStyle(android.graphics.Paint.Style.STROKE);p.setStrokeWidth(1.8f);p.setStrokeCap(android.graphics.Paint.Cap.ROUND);p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
                android.graphics.Path path=new android.graphics.Path();path.moveTo(9,7);path.cubicTo(9,-9,-5,-9,-9,0);path.moveTo(-9,-7);path.lineTo(-9,0);path.lineTo(-2,0);c.drawPath(path,p);c.restore();
            }
        };v.setContentDescription(forward?"Вернуть действие":"Отменить действие");v.setEnabled(enabled);v.setOnClickListener(x->restoreHistory(forward));return v;
    }
    private String snapshot() throws Exception {
        JSONArray tasks = new JSONArray();
        for (Task task : roots) tasks.put(toJson(task));
        JSONArray projectList = new JSONArray();
        for (Map.Entry<String, String> project : projects.entrySet()) {
            projectList.put(new JSONObject().put("id", project.getKey()).put("name", project.getValue())
                .put("state", projectState(project.getKey())).put("test", testProjects.contains(project.getKey())));
        }
        return new JSONObject().put("projects", projectList).put("tasks", tasks)
            .put("locallyDeleted", new JSONObject(locallyDeleted)).toString();
    }

    private void readSnapshot(String data) throws Exception {
        LinkedHashMap<String, String> restoredProjects = new LinkedHashMap<>();
        Map<String, String> restoredStates = new HashMap<>();
        Set<String> restoredTests = new HashSet<>();
        JSONArray tasks;
        JSONObject deleted = null;
        if (data.trim().startsWith("[")) {
            tasks = new JSONArray(data);
            if (tasks.length() > 0) restoredProjects.put(DEFAULT_PROJECT, "Мои задачи");
        } else {
            JSONObject state = new JSONObject(data);
            JSONArray entries = state.getJSONArray("projects");
            for (int i = 0; i < entries.length(); i++) {
                JSONObject project = entries.getJSONObject(i);
                String id = project.getString("id");
                String name = project.getString("name");
                restoredProjects.put(id, name);
                restoredStates.put(id, project.optString("state", PROJECT_ACTIVE));
                if (project.optBoolean("test") || name.startsWith("Тестовый импорт: ")) restoredTests.add(id);
            }
            tasks = state.getJSONArray("tasks");
            deleted = state.optJSONObject("locallyDeleted");
        }
        boolean splitLegacyProject = "Мои задачи".equals(restoredProjects.get(DEFAULT_PROJECT));
        ArrayList<Task> restoredTasks = new ArrayList<>();
        LinkedHashMap<String, String> migratedProjects = new LinkedHashMap<>();
        for (int i = 0; i < tasks.length(); i++) {
            Task task = fromJson(tasks.getJSONObject(i));
            if (splitLegacyProject && DEFAULT_PROJECT.equals(task.projectId)) {
                String key = migrationNamespace() + ":" + task.id;
                task.projectId = UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                migratedProjects.put(task.projectId, task.name);
            } else {
                restoredProjects.putIfAbsent(task.projectId, "Мои задачи");
            }
            restoredTasks.add(task);
        }
        projects.clear();
        for (Map.Entry<String, String> project : restoredProjects.entrySet()) {
            if (splitLegacyProject && DEFAULT_PROJECT.equals(project.getKey())) {
                projects.putAll(migratedProjects);
            } else {
                projects.put(project.getKey(), project.getValue());
            }
        }
        projectStates.clear();
        projectStates.putAll(restoredStates);
        testProjects.clear();
        testProjects.addAll(restoredTests);
        roots.clear();
        roots.addAll(restoredTasks);
        locallyDeleted.clear();
        if (deleted != null) {
            for (Iterator<String> keys = deleted.keys(); keys.hasNext();) {
                String id = keys.next();
                locallyDeleted.put(id, deleted.optInt(id, 0));
            }
        }
    }

    private String migrationNamespace() {
        android.content.SharedPreferences prefs = getPreferences(Context.MODE_PRIVATE);
        String namespace = prefs.getString("project_migration_namespace", null);
        if (namespace == null) {
            namespace = UUID.randomUUID().toString();
            if (!prefs.edit().putString("project_migration_namespace", namespace).commit()) {
                throw new IllegalStateException("Could not save project migration namespace");
            }
        }
        return namespace;
    }
    private void push(ArrayDeque<String> stack,String value){stack.addLast(value);while(stack.size()>50)stack.removeFirst();}
    private void remember(){try{push(undo,snapshot());redo.clear();}catch(Exception e){android.util.Log.e("Decomposer","History failed",e);}}
    private void restoreHistory(boolean forward){ArrayDeque<String> source=forward?redo:undo,target=forward?undo:redo;if(source.isEmpty())return;
        try{String current=snapshot();readSnapshot(source.peekLast());
            long id=active==null?-1:active.id;source.removeLast();push(target,current);if(!projects.containsKey(currentProject)||PROJECT_DELETED.equals(projectState(currentProject)))currentProject=null;active=null;for(Task t:roots)if(t.id==id)active=t;focusId=-1;save();render();
        }catch(Exception e){android.util.Log.e("Decomposer","Restore failed",e);}
    }
    private Task copyTask(Task source, boolean retainStatus) {
        Task copy = new Task(nextId++, source.name);
        copy.cloudTaskId = UUID.randomUUID().toString();
        copy.projectId = source.projectId;
        copy.comment = source.comment;
        copy.permanent = source.permanent;
        copy.expanded = source.expanded;
        if (retainStatus) {
            copy.done = source.done;
            copy.working = source.working;
            copy.waiting = source.waiting;
            copy.paused = source.paused;
        }
        for (Task child : source.children) copy.children.add(copyTask(child, retainStatus));
        return copy;
    }
    private List<Task> siblings(Task t,List<Task> list){if(list.contains(t))return list;for(Task c:list){List<Task> found=siblings(t,c.children);if(found!=null)return found;}return null;}
    private void duplicate(Task t){List<Task> list=siblings(t,roots);if(list==null)return;remember();list.add(list.indexOf(t)+1,copyTask(t, false));save();render();}
    private void readHistory(String key,ArrayDeque<String> stack)throws Exception{JSONArray a=new JSONArray(getPreferences(Context.MODE_PRIVATE).getString(key,"[]"));for(int i=0;i<a.length();i++)push(stack,a.getString(i));}
    private void save(){try{for(Task t:roots)clearFinished(t);getPreferences(Context.MODE_PRIVATE).edit().putString("projects_state",snapshot()).putString("undo",new JSONArray(undo).toString()).putString("redo",new JSONArray(redo).toString()).apply();sheetsConnection.onLocalSave();}catch(Exception e){android.util.Log.e("Decomposer","Save failed",e);}}
    private void load(){try{String data=getPreferences(Context.MODE_PRIVATE).getString("projects_state",null);if(data==null)data=getPreferences(Context.MODE_PRIVATE).getString("tasks",null);if(data==null)return;readSnapshot(data);readHistory("undo",undo);readHistory("redo",redo);}catch(Exception e){android.util.Log.e("Decomposer","Load failed",e);}}
}
