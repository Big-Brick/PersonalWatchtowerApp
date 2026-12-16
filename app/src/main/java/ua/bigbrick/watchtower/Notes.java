package ua.bigbrick.watchtower;

import android.app.AlertDialog;
import android.view.*;
import android.widget.*;
import android.text.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import org.json.*;
import ua.bigbrick.watchtower.Catalog.Entry;
import static ua.bigbrick.watchtower.MainActivity.*;

final class Notes {
    private final MainActivity a;
    Notes(MainActivity activity) { a=activity; }
    static JSONObject json(Object... pairs) {
        JSONObject object=new JSONObject();
        try {
            for (int i=0;i<pairs.length;i+=2) object.put((String)pairs[i],pairs[i+1]);
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        return object;
    }
    private static final String[] LEVELS={"Low","Normal","High","Critical"};
    private static final String[] LEVEL_NAMES={"Низька","Звичайна","Висока","Критична"};
    private static final String[] UNITS={"once","minute","hour","day","week","month","year"};
    private static final String[] INTERVALS={"Один раз","Хвилини","Години","Дні","Тижні","Місяці","Роки"};
    private static final String[] VIEWS={"Активні","З нагадуваннями","Дедлайни","Завдання","Без тегів","Архів","Дерево тегів"};
    private static final String[] ORIGINS={"Усі автори","Мої","Від агента"};
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm",Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);
    private static String local(String utc) {
        return utc.isEmpty()?"":Instant.parse(utc).atZone(Catalog.KYIV).format(DATE);
    }
    private static String utc(EditText value) {
        return Client.iso(LocalDateTime.parse(text(value),DATE).atZone(Catalog.KYIV).toInstant().toEpochMilli());
    }
    private List<Entry> related(String type,String field,String id) {
        List<Entry> rows=new ArrayList<>();
        for (Entry e:a.catalog.rows(type)) if (e.get(field).equals(id)) rows.add(e);
        return rows;
    }
    private List<Entry> reminders(Entry n) {
        List<Entry> list=related("reminders","note_id",n.key);
        list.sort(Comparator.comparing(r->r.get("next_at").isEmpty()?"~":r.get("next_at")));
        return list;
    }
    private static boolean deadline(Entry r) { return "deadline".equals(r.get("kind")); }
    private static int level(Entry r) {
        int base=Math.max(0,Arrays.asList(LEVELS).indexOf(r.get("priority")));
        long left=ReminderAlarms.time(r.get("next_at"))-System.currentTimeMillis();
        int extra=left<=0?3:left<=86400000?2:left<=604800000?1:0;
        return Math.min(3,base+(deadline(r)?extra:0));
    }
    private String due(Entry r) {
        if (r.is("_queued")) return "Виконано · у черзі";
        if (r.get("next_at").isEmpty()) return "Завершено";
        String when=(deadline(r)?"До ":"На ")+Catalog.date(r.get("next_at"));
        if (deadline(r) && ReminderAlarms.time(r.get("next_at"))<System.currentTimeMillis()) when="Прострочено · "+when;
        if (Catalog.snoozed(r)) when+=" · Відкладено до "+Catalog.date(r.get("snoozed_until"));
        return when+" · "+LEVEL_NAMES[level(r)];
    }
    private void open(Entry item) { a.push(new Screen(item.type,item,null)); }
    private AlertDialog.Builder dialog(String title) { return new AlertDialog.Builder(a).setTitle(title); }
    private void confirm(String title,JSONObject cmd) {
        dialog(title).setNegativeButton("Скасувати",null)
            .setPositiveButton("Так",(d,w)->a.writeNote(cmd,null)).show();
    }
    private void choose(String title,String[] names,java.util.function.IntConsumer select) {
        if (names.length==0) { a.notifyUser("Немає доступних записів"); return; }
        dialog(title).setItems(names,(d,i)->select.accept(i)).show();
    }
    private LinearLayout row(LinearLayout parent) {
        LinearLayout line=new LinearLayout(a);
        parent.addView(line);
        return line;
    }
    private void action(LinearLayout line,String name,Runnable callback) {
        Button button=a.button(name,callback);
        button.setTextSize(14);
        button.setMinWidth(0);
        line.addView(button,new LinearLayout.LayoutParams(0,-2,1));
    }
    private void heading(LinearLayout body,String label) {
        TextView view=a.label(label,20,DARK,true);
        view.setPadding(0,a.dp(16),0,a.dp(6));
        body.addView(view);
    }
    void permission() {
        if (android.os.Build.VERSION.SDK_INT>=33 && a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=0
                && !a.getSharedPreferences("cache",0).getBoolean("asked",false)) {
            a.getSharedPreferences("cache",0).edit().putBoolean("asked",true).apply();
            a.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},81);
        }
    }
    void settings(LinearLayout body) {
        heading(body,"Нагадування");
        body.addView(a.label("Віджет рахує нотатки з близькими або простроченими дедлайнами та загальну кількість із дедлайнами.",14,MUTED,false));
        body.addView(a.button("Близькі дедлайни · "+ReminderAlarms.horizon(a)+" год",()->{
            int[] hours={1,6,12,24,48,72,168};
            choose("Горизонт віджета",new String[]{"1 год","6 год","12 год","24 год","48 год","72 год","7 днів"},i->{
                a.getSharedPreferences("cache",0).edit().putInt("hours",hours[i]).apply();
                a.render();
                a.sendBroadcast(new android.content.Intent(a,ReminderAlarms.class));
            });
        }));
        body.addView(a.button("Сповіщення Android",()->a.startActivity(new android.content.Intent(
            android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,a.getPackageName()))));
    }
    private String path(Entry t) {
        Deque<String> parts=new ArrayDeque<>();
        Set<String> seen=new HashSet<>();
        while (t!=null && seen.add(t.key)) {
            parts.addFirst(t.get("name"));
            t=a.catalog.find("tags",t.get("parent_id"));
        }
        return String.join(" › ",parts);
    }
    private List<Entry> tags() {
        List<Entry> tags=new ArrayList<>(a.catalog.rows("tags"));
        tags.sort(Comparator.comparing(this::path));
        return tags;
    }
    private Set<String> tagIds(Entry n) {
        Set<String> ids=new LinkedHashSet<>();
        if (n!=null) for (Entry x:related("note_tags","note_id",n.key)) ids.add(x.get("tag_id"));
        return ids;
    }
    private String tagNames(Set<String> ids) {
        StringJoiner names=new StringJoiner("  ·  ");
        for (String key:ids) names.add(path(a.catalog.find("tags",key)));
        return names.toString();
    }
    private void selectTags(Set<String> selected,Runnable update) {
        List<Entry> tags=tags();
        if (tags.isEmpty()) { a.notifyUser("Спершу створи тег у розділі «Дерево тегів»"); return; }
        boolean[] checked=new boolean[tags.size()];
        String[] names=new String[tags.size()];
        for(int i=0;i<tags.size();i++) {
            names[i]=path(tags.get(i));
            checked[i]=selected.contains(tags.get(i).key);
        }
        dialog("Теги").setMultiChoiceItems(names,checked,(d,i,on)->checked[i]=on)
                .setPositiveButton("Застосувати",(d,w)->{
                    selected.clear();
                    for(int i=0;i<tags.size();i++) if(checked[i]) selected.add(tags.get(i).key);
                    update.run();
                }).setNegativeButton("Скасувати",null).show();
    }
    private boolean matches(Set<String> ids,Set<String> selected) {
        if (selected.isEmpty()) return true;
        for (String id:ids) {
            Entry t=a.catalog.find("tags",id);
            while(t!=null) {
                if (selected.contains(t.key)) return true;
                t=a.catalog.find("tags",t.get("parent_id"));
            }
        }
        return false;
    }
    void render(LinearLayout body) {
        Screen s=a.current;
        if (s.item!=null) { detail(body,s.item); return; }
        heading(body,"Нотатки");
        LinearLayout top=row(body);
        action(top,VIEWS[s.filter]+" ▾",()->choose("Розділ",VIEWS,i->{
            s.filter=i; s.scroll=0; s.limit=25; a.render();
        }));
        if (s.filter==6) {
            action(top,"+ Тег",()->editTag(null));
            for (Entry t:tags()) {
                body.addView(a.button(path(t),()->choose("Тег",new String[]{"Показати нотатки","Змінити","Видалити"},i->{
                    if (i==0) {s.tags.clear();s.tags.add(t.key);s.origin=s.filter=0;s.query="";a.render();}
                    else if (i==1) editTag(t);
                    else confirm("Видалити тег без дочірніх тегів?",json("op","delete_tag","id",t.key));
                })));
            }
            return;
        }
        action(top,"+ Нотатка",()->edit(null,null,""));
        LinearLayout filters=row(body);
        action(filters,ORIGINS[s.origin]+" ▾",()->choose("Автор",ORIGINS,i->{s.origin=i;a.render();}));
        action(filters,s.tags.isEmpty()?"Теги ▾":"Теги · "+s.tags.size(),()->selectTags(s.tags,a::render));
        if (!s.tags.isEmpty()) body.addView(a.label(tagNames(s.tags),14,GREEN,true));
        EditText search=new EditText(a);
        search.setHint("Пошук у назві й тексті");
        search.setSingleLine(); search.setText(s.query); body.addView(search);
        LinearLayout cards=a.column(); body.addView(cards);
        Runnable redraw=()->{
            cards.removeAllViews();
            List<Entry> notes=new ArrayList<>();
            Map<String,String> firstDue=new HashMap<>();
            for (Entry n:a.catalog.rows("notes")) {
                if (n.is("archived")!=(s.filter==5)) continue;
                if (s.origin!=0 && (s.origin==1)!=n.get("origin").equals("user")) continue;
                if (!(n.get("title")+" "+n.get("content")).toLowerCase(Locale.ROOT).contains(s.query.trim().toLowerCase(Locale.ROOT))) continue;
                Set<String> ids=tagIds(n);
                if (!matches(ids,s.tags) || s.filter==4 && !ids.isEmpty()) continue;
                if (s.filter==3 && (!n.is("task") || !n.get("completed_at").isEmpty())) continue;
                for (Entry r:reminders(n)) if (!r.get("next_at").isEmpty() && (s.filter!=2 || deadline(r))) {
                    firstDue.put(n.key,r.get("next_at")); break;
                }
                if ((s.filter==1 || s.filter==2) && !firstDue.containsKey(n.key)) continue;
                notes.add(n);
            }
            notes.sort(Comparator.comparing((Entry n)->n.get("updated_at")).reversed());
            if (s.filter==1 || s.filter==2) notes.sort(Comparator.comparing(n->firstDue.get(n.key)));
            cards.addView(a.label("Знайдено · "+notes.size(),14,MUTED,false));
            for (Entry n:notes.subList(0,Math.min(notes.size(),s.limit))) {
                a.card(cards,n);
                LinearLayout card=(LinearLayout)cards.getChildAt(cards.getChildCount()-1);
                String tags=tagNames(tagIds(n));
                if (!tags.isEmpty()) card.addView(a.label(tags,13,GREEN,true));
                if (n.is("task")) card.addView(a.label(n.get("completed_at").isEmpty()?"До виконання":"Виконано",14,DARK,true));
                for (Entry r:reminders(n)) if (r.get("next_at").equals(firstDue.get(n.key))) {
                    card.addView(a.label(due(r),14,deadline(r)?0xff9c4200:GREEN,true));break;
                }
            }
            if(notes.size()>s.limit) cards.addView(a.button("Показати ще",()->{s.limit+=25;a.render();}));
        };
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence v,int x,int y,int z){}
            public void onTextChanged(CharSequence v,int x,int y,int z){}
            public void afterTextChanged(Editable value){s.query=value.toString();s.limit=25;redraw.run();}
        });
        redraw.run();
    }
    private static String text(EditText field) { return field.getText().toString().trim(); }
    private EditText input(LinearLayout body,String caption,String value,boolean multiline) {
        body.addView(a.label(caption,14,GREEN,true));
        EditText box=new EditText(a);
        box.setSingleLine(!multiline);
        if (multiline) box.setMinLines(3);
        box.setText(value);
        body.addView(box);
        return box;
    }
    private Spinner pick(LinearLayout body,String title,String[] names,int index) {
        body.addView(a.label(title,14,GREEN,true));
        Spinner choice=new Spinner(a);
        choice.setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_spinner_dropdown_item,names));
        choice.setSelection(Math.max(0,index));
        body.addView(choice);
        return choice;
    }
    private CheckBox check(LinearLayout body,String title,boolean on) {
        CheckBox flag=new CheckBox(a);
        flag.setText(title); flag.setChecked(on);body.addView(flag);return flag;
    }
    private void form(String title,LinearLayout body,java.util.function.Supplier<JSONObject> submit) {
        ScrollView view=new ScrollView(a);
        int p=a.dp(18);
        body.setPadding(p,p,p,p);
        view.addView(body);
        AlertDialog d=dialog(title).setView(view).setNegativeButton("Скасувати",null)
                .setPositiveButton("Зберегти",null).show();
        Button button=d.getButton(AlertDialog.BUTTON_POSITIVE);
        button.setOnClickListener(v->{
            try { a.writeNote(submit.get(),d::dismiss); }
            catch (RuntimeException e) { a.notifyUser("Перевір назву, дати та параметри повтору."); }
        });
    }
    private static String key(Entry e) { return e==null?null:e.key; }
    private static int rev(Entry e) { return e==null?0:e.data.optInt("revision"); }
    private void editTag(Entry t) {
        LinearLayout body=a.column();
        EditText name=input(body,"Назва",t==null?"":t.get("name"),false);
        List<Entry> tags=tags();
        tags.remove(t);
        List<String> options=new ArrayList<>(); options.add("Кореневий тег");
        int index=0;
        for (Entry parent:tags) {
            options.add(path(parent));
            if (t!=null && parent.key.equals(t.get("parent_id"))) index=options.size()-1;
        }
        Spinner parent=pick(body,"Батьківський тег",options.toArray(new String[0]),index);
        form("Тег",body,()->{
            int i=parent.getSelectedItemPosition();
            if (text(name).isEmpty()) throw new IllegalArgumentException();
            return json("op","tag","id",key(t),"revision",rev(t),"name",text(name),
                    "parent_id",i==0?null:tags.get(i-1).key);
        });
    }
    private Spinner priority(LinearLayout body,Entry item) {
        return pick(body,"Базова критичність",LEVEL_NAMES,item==null?1:Arrays.asList(LEVELS).indexOf(item.get("priority")));
    }
    private void edit(Entry n,Entry source,String selection) {
        LinearLayout body=a.column();
        EditText title=input(body,"Назва",n!=null?n.get("title"):source==null?"":source.get("title"),false);
        EditText content=input(body,"Текст",n==null?selection:n.get("content"),true);
        Set<String> ids=tagIds(n);
        TextView selected=a.label(tagNames(ids),14,GREEN,true);
        body.addView(selected);
        body.addView(a.button("Обрати теги",()->selectTags(ids,()->selected.setText(tagNames(ids)))));
        CheckBox task=check(body,"Також завдання",n!=null && n.is("task"));
        Spinner priority=priority(body,n);
        form(n==null?"Нова нотатка":"Редагування",body,()->{
            if(text(title).isEmpty()) throw new IllegalArgumentException();
            return json("op","save","id",key(n),"revision",rev(n),"title",text(title),
                    "content",content.getText().toString(),"task",task.isChecked(),
                    "priority",LEVELS[priority.getSelectedItemPosition()],"tag_ids",new JSONArray(ids),
                    "news_ids",source==null?null:new JSONArray().put(source.key));
        });
    }
    private static JSONObject rule(Entry r) {
        try { if (r!=null) return new JSONObject(r.get("rule")); }
        catch (JSONException ignored) {}
        return new JSONObject();
    }
    private void reminder(Entry n,Entry r) {
        LinearLayout body=a.column();
        JSONObject rule=rule(r);
        EditText label=input(body,"Опис",r==null?"":r.get("label"),false);
        Spinner kind=pick(body,"Тип",new String[]{"На певний час","Дедлайн · виконати до"},r!=null && deadline(r)?1:0);
        Spinner priority=priority(body,r==null?n:r);
        EditText date=input(body,"Перший запуск · Київ · РРРР-ММ-ДД ГГ:ХХ",
                r==null?ZonedDateTime.now(Catalog.KYIV).plusHours(1).format(DATE):local(r.get("start_at")),false);
        Spinner unit=pick(body,"Повтор",INTERVALS,Arrays.asList(UNITS).indexOf(rule.optString("unit")));
        EditText every=input(body,"Інтервал",String.valueOf(rule.optInt("every",1)),false);
        every.setInputType(InputType.TYPE_CLASS_NUMBER);
        String days=rule.optString("weekdays","[]").replace("[","").replace("]","");
        EditText weekdays=input(body,"Щотижня · дні через кому, Пн 1 … Нд 7",days,false);
        CheckBox last=check(body,"В останній день місяця",rule.optBoolean("last"));
        EditText end=input(body,"Повторювати до · необов’язково",rule.isNull("until")?"":local(rule.optString("until")),false);
        CheckBox all=check(body,"Зберігати кожен пропущений повтор","all".equals(rule.optString("missed")));
        form("Нагадування",body,()->{
            String u=UNITS[unit.getSelectedItemPosition()];
            JSONArray selected=new JSONArray();
            if ("week".equals(u) && !text(weekdays).isEmpty())
                for (String x:text(weekdays).split(",")) {
                    int day=Integer.parseInt(x.trim());
                    if(day<1 || day>7) throw new IllegalArgumentException();
                    selected.put(day);
                }
            JSONObject repeat=json("unit",u,"every",Integer.parseInt(text(every)),"weekdays",selected,
                    "last",last.isChecked(),"missed",all.isChecked()?"all":"merge","until",text(end).isEmpty()?null:utc(end));
            String start=r!=null && text(date).equals(local(r.get("start_at")))?r.get("start_at"):utc(date);
            return json("op","reminder","note_id",n.key,"id",key(r),"revision",rev(r),"label",text(label),
                    "kind",kind.getSelectedItemPosition()==0?"simple":"deadline","start_at",start,"rule",repeat,
                    "priority",LEVELS[priority.getSelectedItemPosition()]);
        });
    }
    private void detail(LinearLayout body,Entry n) {
        heading(body,n.get("title"));
        body.addView(a.label(a.catalog.status(n)+" · "+Catalog.date(n.get("updated_at")),14,GREEN,true));
        a.field(body,"Теги",tagNames(tagIds(n)));
        a.field(body,"Текст",n.get("content"));
        if (n.is("task")) {
            boolean done=!n.get("completed_at").isEmpty();
            a.field(body,"Завдання",done?"Виконано · "+Catalog.date(n.get("completed_at")):LEVEL_NAMES[level(n)]);
            if (Catalog.snoozed(n)) a.field(body,"Відкладено до",Catalog.date(n.get("snoozed_until")));
            if (n.is("_queued")) body.addView(a.label("У черзі",14,GREEN,true));
            else if (!n.is("archived")) body.addView(a.button(done?"Відкрити знову":"Виконати завдання",()->{
                if (done) a.writeNote(json("op","task","id",n.key,"done",false,"revision",rev(n)),null);
                else a.change(n,"task",0,0);
            }));
        }
        LinearLayout options=row(body);
        action(options,"Змінити",()->edit(n,null,""));
        action(options,n.is("archived")?"Відновити":"В архів",()->a.writeNote(json("op","archive","id",n.key,
                "revision",rev(n),"archived",!n.is("archived")),null));
        heading(body,"Нагадування");
        for (Entry r:reminders(n)) {
            String description=(deadline(r)?"Дедлайн":"На час")+" · "+r.get("label");
            JSONObject rule=rule(r);
            int unit=Arrays.asList(UNITS).indexOf(rule.optString("unit"));
            if (unit>0) description+=" · "+INTERVALS[unit]+" × "+rule.optInt("every",1);
            a.field(body,description,due(r));
            if (!n.is("archived") && !r.get("next_at").isEmpty()) {
                LinearLayout buttons=row(body);
                action(buttons,"Виконано",()->a.change(r,"finish",0,0));
                action(buttons,"Відкласти",()->a.chooseSnooze(r));
                action(buttons,"Пропустити",()->confirm("Пропустити цей запуск?",
                        json("op","skip","id",r.key,"due",r.get("next_at"))));
            }
            LinearLayout manage=row(body);
            action(manage,"Змінити",()->reminder(n,r));
            action(manage,"Видалити",()->confirm("Видалити нагадування й історію?",
                    json("op","delete_reminder","id",r.key,"revision",rev(r))));
            List<Entry> history=related("reminder_occurrences","reminder_id",r.key);
            history.sort(Comparator.comparing((Entry h)->h.get("acted_at")).reversed());
            if(!history.isEmpty()) body.addView(a.button("Історія · "+history.size(),()->{
                List<String> lines=new ArrayList<>();
                for (Entry h:history) lines.add(Catalog.date(h.get("due_at"))+"\n"+
                        ("completed".equals(h.get("state"))?"Виконано":"Пропущено")+" · "+Catalog.date(h.get("acted_at")));
                dialog("Історія").setItems(lines.toArray(new String[0]),null).show();
            }));
        }
        body.addView(a.button("+ Нагадування",()->reminder(n,null)));
        heading(body,"Пов’язані новини");
        links(body,n,true);
        body.addView(a.button("Видалити нотатку",()->confirm("Видалити нотатку з нагадуваннями?",
                json("op","delete_note","id",n.key,"revision",rev(n)))));
    }
    private void links(LinearLayout body,Entry source,boolean fromNote) {
        String table=fromNote?"news":"notes";
        Set<String> linked=new HashSet<>();
        for (Entry link:related("note_news",fromNote?"note_id":"news_id",source.key)) {
            String id=link.get(fromNote?"news_id":"note_id");
            linked.add(id);
            Entry item=a.catalog.find(table,id);
            if(item==null) continue;
            body.addView(a.button(a.catalog.title(item),()->open(item)));
            body.addView(a.button("Відв’язати",()->confirm("Прибрати зв’язок?",json("op","link",
                    "id",link.get("note_id"),"news_id",link.get("news_id"),"remove",true))));
        }
        body.addView(a.button(fromNote?"Прив’язати новину":"Прив’язати нотатку",()->{
            List<Entry> options=new ArrayList<>(a.catalog.rows(table));
            options.removeIf(e->linked.contains(e.key));
            options.sort(Comparator.comparing(a.catalog::time).reversed());
            String[] titles=new String[options.size()];
            for (int i=0;i<titles.length;i++) titles[i]=a.catalog.title(options.get(i));
            choose("Прив’язати",titles,i->a.writeNote(json("op","link","id",fromNote?source.key:options.get(i).key,
                    "news_id",fromNote?options.get(i).key:source.key),null));
        }));
    }
    void news(LinearLayout body,Entry e) {
        heading(body,"Нотатки");
        body.addView(a.button("+ Нотатка з новини",()->edit(null,e,a.current.openText)));
        links(body,e,false);
    }
    void selection(TextView text,Entry news) {
        text.setCustomSelectionActionModeCallback(new ActionMode.Callback(){
            public boolean onCreateActionMode(ActionMode mode,Menu menu) {
                menu.add(0,2001,0,"У нотатку");return true;
            }
            public boolean onPrepareActionMode(ActionMode mode,Menu menu){return false;}
            public void onDestroyActionMode(ActionMode mode){}
            public boolean onActionItemClicked(ActionMode mode,MenuItem item){
                if (item.getItemId()!=2001) return false;
                int i=text.getSelectionStart(),j=text.getSelectionEnd();
                if(i<0 || j<0) return false;
                String value=text.getText().subSequence(Math.min(i,j),Math.max(i,j)).toString();
                mode.finish(); edit(null,news,value);return true;
            }
        });
    }
    void policy(LinearLayout body,Entry worker) {
        Entry setting=a.catalog.find("note_policies",worker.key);
        boolean allowed=setting==null || setting.is("allow_notes");
        body.addView(a.button(allowed?"Заборонити автоматичні нотатки":"Дозволити автоматичні нотатки",
                ()->a.writeNote(json("op","policy","id",worker.key,"allow",!allowed),null)));
    }
}
