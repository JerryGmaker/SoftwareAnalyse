package cn.edu.group2.academic;

import java.util.*;
import java.util.function.Supplier;
import jakarta.servlet.http.HttpServletResponse;

/** Request-local timings. No query, user, token or model response is logged. */
final class SearchTrace {
    private static final ThreadLocal<SearchTrace> active=new ThreadLocal<>();
    private final Map<String,Long> phases=new LinkedHashMap<>();
    private final long start=System.nanoTime();
    private long last=start;

    static void mark(String phase) {
        var trace=active.get();
        if(trace==null) return;
        long now=System.nanoTime();
        trace.phases.merge(phase,now-trace.last,Long::sum);
        trace.last=now;
    }
    static Object measure(HttpServletResponse response,String tail,Supplier<Object> action) {
        var trace=new SearchTrace();
        active.set(trace);
        try {return action.get();}
        finally {
            mark(tail);
            active.remove();
            trace.phases.put("total",System.nanoTime()-trace.start);
            var header=new StringJoiner(", ");
            trace.phases.forEach((name,nanos)->header.add(name+";dur="+Math.round(nanos/1000.0)/1000.0));
            response.setHeader("Server-Timing",header.toString());
            response.setHeader("X-Search-Request",UUID.randomUUID().toString());
        }
    }
}
