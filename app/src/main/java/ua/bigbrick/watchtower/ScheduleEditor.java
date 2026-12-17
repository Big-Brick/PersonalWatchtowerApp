package ua.bigbrick.watchtower;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.time.*;
import java.util.Locale;

final class ScheduleEditor {
    private final MainActivity a;
    private final Catalog.Entry worker;
    private final String[] types = {"daily","weekly","monthly","once"};
    private final String[] labels = {"Щодня","Щотижня","Щомісяця","Одноразово"};
    private final CheckBox[] weekdays = new CheckBox[7];
    private LocalTime time;
    private LocalDate date;

    ScheduleEditor(MainActivity a, Catalog.Entry worker) { this.a=a; this.worker=worker; }

    void show() {
        try {
            JSONObject old = new JSONObject(worker.get("schedule"));
            int selected = java.util.Arrays.asList(types).indexOf(old.getString("type"));
            if (selected < 0) throw new JSONException("Unknown schedule type");
            time = LocalTime.parse(old.getString("time"));
            date = old.has("date") ? LocalDate.parse(old.getString("date")) : LocalDate.now(Catalog.KYIV);
            LinearLayout form = new LinearLayout(a);
            form.setOrientation(LinearLayout.VERTICAL);
            int pad=(int)(20*a.getResources().getDisplayMetrics().density);
            form.setPadding(pad,0,pad,pad);
            Spinner type = new Spinner(a);
            ArrayAdapter<String> adapter = new ArrayAdapter<>(a,android.R.layout.simple_spinner_dropdown_item,labels);
            type.setAdapter(adapter);
            form.addView(type);
            Button clock = new Button(a);
            clock.setText(timeText());
            clock.setOnClickListener(v -> new TimePickerDialog(a,(picker,h,m)->{
                time=LocalTime.of(h,m); clock.setText(timeText());
            },time.getHour(),time.getMinute(),true).show());
            form.addView(clock);
            LinearLayout week = new LinearLayout(a);
            week.setOrientation(LinearLayout.VERTICAL);
            String[] days={"Понеділок","Вівторок","Середа","Четвер","П’ятниця","Субота","Неділя"};
            JSONArray previous=old.optJSONArray("weekdays");
            for(int i=0;i<7;i++) {
                weekdays[i]=new CheckBox(a);
                weekdays[i].setText(days[i]);
                if(previous!=null) for(int j=0;j<previous.length();j++)
                    if(previous.optInt(j)==i+1) weekdays[i].setChecked(true);
                week.addView(weekdays[i]);
            }
            form.addView(week);
            LinearLayout month = new LinearLayout(a);
            TextView monthLabel=new TextView(a); monthLabel.setText("Число місяця");
            month.addView(monthLabel);
            NumberPicker day = new NumberPicker(a);
            day.setMinValue(1); day.setMaxValue(31);
            day.setValue(old.optInt("day",1));
            month.addView(day); form.addView(month);
            Button calendar = new Button(a);
            calendar.setText(date.toString());
            calendar.setOnClickListener(v -> new DatePickerDialog(a,(picker,y,m,d)->{
                date=LocalDate.of(y,m+1,d); calendar.setText(date.toString());
            },date.getYear(),date.getMonthValue()-1,date.getDayOfMonth()).show());
            form.addView(calendar);
            type.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
                public void onNothingSelected(AdapterView<?> p) {}
                public void onItemSelected(AdapterView<?> p,View v,int pos,long id) {
                    week.setVisibility(pos==1?View.VISIBLE:View.GONE);
                    month.setVisibility(pos==2?View.VISIBLE:View.GONE);
                    calendar.setVisibility(pos==3?View.VISIBLE:View.GONE);
                }
            });
            type.setSelection(selected);
            ScrollView scroll = new ScrollView(a);
            scroll.addView(form);
            AlertDialog dialog = new AlertDialog.Builder(a).setTitle("Редагувати графік · Київ")
                    .setView(scroll).setNegativeButton("Скасувати",null).setPositiveButton("Переглянути",null).create();
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    int pos=type.getSelectedItemPosition();
                    JSONObject schedule=new JSONObject().put("type",types[pos]).put("time",timeText());
                    if(pos==1) {
                        JSONArray chosen=new JSONArray();
                        for(int i=0;i<7;i++) if(weekdays[i].isChecked()) chosen.put(i+1);
                        if(chosen.length()==0) { a.notifyUser("Вибери хоча б один день тижня."); return; }
                        schedule.put("weekdays",chosen);
                    } else if(pos==2) schedule.put("day",day.getValue());
                    else if(pos==3) schedule.put("date",date.toString());
                    JSONObject request=new JSONObject().put("op","preview").put("id",worker.key)
                            .put("revision",worker.data.getInt("revision")).put("schedule",schedule);
                    if(a.scheduleCommand(request,result->confirm(result,schedule))) dialog.dismiss();
                } catch(JSONException e) { a.notifyUser("Некоректний графік."); }
            });
        } catch(JSONException | DateTimeException error) {
            a.notifyUser("Не вдалося прочитати графік. Онови дані.");
        }
    }

    private String timeText() { return String.format(Locale.ROOT,"%02d:%02d",time.getHour(),time.getMinute()); }

    private void confirm(JSONObject result, JSONObject schedule) {
        try {
            JSONObject impact=result.getJSONArray("impacts").getJSONObject(0);
            JSONObject before=impact.getJSONObject("before"), after=impact.getJSONObject("after");
            if(!impact.getBoolean("changed")) { a.notifyUser("Графік не змінився."); return; }
            String from=before.isNull("next_due_at")?"—":Catalog.date(before.getString("next_due_at"));
            String to=after.isNull("next_due_at")?"—":Catalog.date(after.getString("next_due_at"));
            String proposed = Catalog.schedule(new Catalog.Entry("workers",worker.key,
                    new JSONObject().put("schedule",after.getJSONObject("schedule").toString())));
            String message=proposed+"\nНаступна перевірка: "+from+" → "+to+" (Київ)\n"
                    +"Запланованих завдань, які буде скасовано: "+impact.getInt("cancelled_jobs");
            JSONObject request=new JSONObject().put("op","apply").put("id",worker.key).put("schedule",schedule)
                    .put("preview_id",result.getString("preview_id")).put("idempotency_key",java.util.UUID.randomUUID().toString());
            new AlertDialog.Builder(a).setTitle("Зберегти новий графік?").setMessage(message)
                    .setNegativeButton("Скасувати",null).setPositiveButton("Зберегти",(d,w)->
                            a.scheduleCommand(request,saved->a.notifyUser(saved.optBoolean("ok")?
                                    "Графік збережено.":"Сайт не підтвердив збереження."))).show();
        } catch(JSONException error) { a.notifyUser("Некоректна відповідь сервера. Онови дані."); }
    }
}
