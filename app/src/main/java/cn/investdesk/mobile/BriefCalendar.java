package cn.investdesk.mobile;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Same SSE/SZSE closures as engine.js. Do not schedule a year we haven't checked. */
final class BriefCalendar {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final LocalTime START = LocalTime.of(14,0), END = LocalTime.of(14,10);
    static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private static final int[][] CLOSED = {
        {20260101,20260103},{20260215,20260223},{20260404,20260406},
        {20260501,20260505},{20260619,20260621},{20260925,20260927},{20261001,20261007},
        {20270101,20270103},{20270205,20270213},{20270403,20270405},
        {20270501,20270505},{20270609,20270609},{20270915,20270915},{20271001,20271007}
    };
    static LocalDateTime now(){return LocalDateTime.now(ZONE);}
    static LocalDate today(){return now().toLocalDate();}
    static boolean known(LocalDate day){return day.getYear()==2026||day.getYear()==2027;}
    static boolean trading(LocalDate day){
        if (!known(day) || day.getDayOfWeek().getValue()>5) return false;
        int n=day.getYear()*10000+day.getMonthValue()*100+day.getDayOfMonth();
        for(int[] pair:CLOSED) if(n>=pair[0] && n<=pair[1]) return false;
        return true;
    }
    static LocalDate previous(LocalDate day){
        for(int i=1;i<=21;i++) if(trading(day.minusDays(i))) return day.minusDays(i);
        throw new IllegalArgumentException("历史交易日历未覆盖");
    }
    static LocalDate next(LocalDate day){
        for(int i=1;i<=21;i++) if(trading(day.plusDays(i))) return day.plusDays(i);
        return null;
    }
    static boolean window(LocalDateTime t){
        return trading(t.toLocalDate())&&!t.toLocalTime().isBefore(START)&&t.toLocalTime().isBefore(END);
    }
    static boolean supplementWindow(LocalDateTime t){
        return trading(t.toLocalDate())&&!t.toLocalTime().isBefore(END);
    }
}
