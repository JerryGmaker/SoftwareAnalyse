package cn.edu.group2.academic;

import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import org.springframework.stereotype.Component;

/** Fixed dimensions only. No SQL, request parameters, route names, user IDs or URLs. */
@Component
final class PlatformMeasurements {
    enum Kind {
        QUERY(500), COUNT(500), UPDATE(500), OPENALEX(3000), CROSSREF(3000), REGISTERED(3000);
        final int slowMs;
        Kind(int slowMs) {this.slowMs=slowMs;}
    }
    private static final class Series {
        final LongAdder count=new LongAdder(),slow=new LongAdder(),errors=new LongAdder(),
            missing=new LongAdder(),elapsed=new LongAdder();
        final LongAccumulator maximum=new LongAccumulator(Long::max,0);
    }
    private final Map<Kind,Series> series=new EnumMap<>(Kind.class);
    private final long started=System.currentTimeMillis();

    PlatformMeasurements() {
        for(var kind:Kind.values()) series.put(kind,new Series());
    }

    <T> T database(Kind kind,Supplier<T> action) {
        return measure(kind,action,ignored->200);
    }

    <T> T measure(Kind kind,Supplier<T> action,ToIntFunction<T> status) {
        long start=System.nanoTime();
        int code=0;
        try {
            T result=action.get();
            code=status.applyAsInt(result);
            return result;
        } finally {
            record(kind,System.nanoTime()-start,code);
        }
    }

    void record(Kind kind,long nanos,int code) {
        Series current=series.get(kind);
        current.elapsed.add(nanos);
        current.maximum.accumulate(nanos);
        if(nanos>=kind.slowMs*1_000_000L) current.slow.increment();
        if(code==0||code>=400) current.errors.increment();
        if(code==404||code==410) current.missing.increment();
        current.count.increment();
    }

    long since() { return started; }
    List<Map<String,Object>> snapshot() {
        var samples=new ArrayList<Map<String,Object>>();
        series.forEach((kind,current)->{
            long count=current.count.sum();
            samples.add(Map.of("name",kind.name(),"thresholdMs",kind.slowMs,"count",count,
                "slow",current.slow.sum(),"errors",current.errors.sum(),"missing",current.missing.sum(),
                "meanMs",current.elapsed.sum()/1_000_000d/Math.max(1,count),"maxMs",current.maximum.get()/1_000_000d));
        });
        return samples;
    }
}
