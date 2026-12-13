package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.ObjectMapper;

class StudyReaderTest {
    final ObjectMapper mapper=new ObjectMapper();
    Map<String,Object> paper(String text) {
        return Map.of("abstractText",text,"revision",21,"title","标题","id","W1","notes","不要上传私人笔记",
            "userId","private_user","files",List.of("private.pdf"));
    }
    @Test void opposingAbstractsPreserveEvidenceAndNoCitationIsInvented(){
        var reader=new StudyReader(mapper,new MockEnvironment());
        for(String original:List.of("本研究发现模型提高准确率。","本研究发现模型降低准确率。")){
            var result=reader.analyze(paper(original),"模型准确率","extract");
            assertEquals(original,result.get("quote"));
            assertEquals(original,((Map<?,?>)result.get("fields")).get("metrics"));
            assertEquals(21,result.get("revision"));
            assertFalse(result.containsKey("doi"));
        }
        assertFalse(reader.analyze(paper(""),"实验结果","extract").containsKey("quote"));
        assertFalse(reader.analyze(paper("仅有概述。"),"样本规模","extract").containsKey("quote"));
        assertFalse(reader.configured());
        assertFalse(reader.analyze(paper("本研究发现模型准确率提高。"),"这篇论文研究了哪些动物？","extract").containsKey("quote"));
        var table=reader.analyze(paper("开源代码可见。样本共有三批。实验条件相同。"),"样本","extract");
        assertEquals(8,((Map<?,?>)table.get("positions")).get("sample"));
        assertEquals("实验条件相同。",((Map<?,?>)table.get("fields")).get("conditions"));
        assertTrue(((Map<?,?>)table.get("fields")).containsKey("openSource"));
    }
    @Test void modelOnlyGetsPublicAbstractAndCannotSupplyAnUnseenQuote()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var calls=new AtomicInteger();
        var payload=new AtomicReference<String>();
        server.createContext("/api/chat", exchange->{
            int n=calls.incrementAndGet();
            payload.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            String content=mapper.writeValueAsString(Map.of("quote",n==1?"模型准确率提高。":"不存在的结果。","answer","提高","translation","Accuracy increased."));
            byte[] bytes=mapper.writeValueAsBytes(Map.of("message",Map.of("content",content)));
            exchange.sendResponseHeaders(n==3?429:200,bytes.length);
            try(var out=exchange.getResponseBody()){out.write(bytes);}
        });
        server.start();
        try{
            var reader=new StudyReader(mapper,new MockEnvironment().withProperty("app.study.enabled","true")
                .withProperty("app.search-agent.model","mock").withProperty("app.search-agent.url","http://127.0.0.1:"+server.getAddress().getPort()));
            var work=paper("模型准确率提高。");
            assertEquals("提高",reader.analyze(work,"准确率如何","translate-en").get("answer"));
            for(String field:List.of("private_user","private.pdf","不要上传私人笔记"))assertFalse(payload.get().contains(field));
            var rejected=reader.analyze(work,"准确率如何","translate-en");
            assertFalse(rejected.containsKey("answer"));
            assertFalse(rejected.containsKey("quote"));
            assertEquals(429,assertThrows(ApiException.class,()->reader.analyze(work,"准确率如何","translate-en")).status);
            assertEquals(3,calls.get());
        }finally{server.stop(0);}
    }
}
