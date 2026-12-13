package cn.edu.group2.academic;

import java.io.ByteArrayOutputStream;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Component;

interface OpenAlexTransport {
    record Response(int status,Map<String,List<String>> headers,String body) {
        String header(String name) {return headers.entrySet().stream().filter(e->e.getKey().equalsIgnoreCase(name)).findFirst().map(e->e.getValue().getFirst()).orElse("");}
    }
    Response get(URI uri,Map<String,String> headers);
}

@Component
class OpenAlexHttpTransport implements OpenAlexTransport {
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();
    static boolean allows(URI uri) {
        if(!"https".equals(uri.getScheme())||!"api.openalex.org".equals(uri.getHost())||uri.getPort()!=-1||uri.getRawUserInfo()!=null||uri.getRawFragment()!=null) return false;
        if(Set.of("/robots.txt","/rate-limit").contains(uri.getRawPath())) return uri.getRawQuery()==null;
        if(!uri.getRawPath().equals("/works")) return false;
        if(uri.getRawQuery()==null) return true;
        var allowed=Set.of("search","search.semantic","rerank","filter","sort","select","page","per_page","cursor");var seen=new HashSet<String>();
        try {
            for(String pair:uri.getRawQuery().split("&",-1)) {
                String[] parts=pair.split("=",2);String key=URLDecoder.decode(parts[0],StandardCharsets.UTF_8);
                if(parts.length!=2||!allowed.contains(key)||!seen.add(key)) return false;
            }
            if(seen.contains("search.semantic")&&(seen.contains("search")||seen.contains("rerank")||seen.contains("page")||seen.contains("cursor"))) return false;
            return !seen.contains("cursor")||!seen.contains("page")&&seen.containsAll(Set.of("filter","per_page"));
        } catch(IllegalArgumentException ex) {return false;}
    }
    @org.springframework.beans.factory.annotation.Autowired
    private PlatformMeasurements metrics;
    public Response get(URI uri,Map<String,String> headers) {
        return metrics==null?fetch(uri,headers):
            metrics.measure(PlatformMeasurements.Kind.OPENALEX,()->fetch(uri,headers),Response::status);
    }
    private Response fetch(URI uri,Map<String,String> headers) {
        if(!allows(uri)) throw new CrawlFailure("UNREGISTERED_ENDPOINT","OpenAlex地址或参数未登记",false);
        var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).GET();headers.forEach(request::header);
        var pending=client.sendAsync(request.build(),info->new LimitedBody());
        try {
            var response=pending.get(25,TimeUnit.SECONDS);
            return new Response(response.statusCode(),response.headers().map(),new String(response.body(),StandardCharsets.UTF_8));
        } catch(InterruptedException ex) {
            pending.cancel(true);Thread.currentThread().interrupt();throw new CrawlFailure("INTERRUPTED","OpenAlex请求被中断",true);
        } catch(TimeoutException ex) {pending.cancel(true);throw new CrawlFailure("NETWORK_ERROR","OpenAlex响应整体超过25秒",true);}
        catch(ExecutionException ex) {
            var failure=RegisteredSourceHttpTransport.requestFailure(ex);
            if(failure.code.equals("TLS_VALIDATION_FAILED")) throw new CrawlFailure(failure.code,"OpenAlex TLS证书校验失败，需核查证书链、有效期及主机名",false);
            if(failure.code.equals("NETWORK_ERROR")) throw new CrawlFailure(failure.code,"OpenAlex网络请求失败",true);
            throw failure;
        }
    }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result=new CompletableFuture<>();
        private Flow.Subscription subscription;
        public CompletionStage<byte[]> getBody() {return result;}
        public void onSubscribe(Flow.Subscription value) {subscription=value;value.request(1);}
        public void onNext(List<ByteBuffer> buffers) {
            for(var buffer:buffers) {
                if((long)bytes.size()+buffer.remaining()>2*1024*1024) {
                    subscription.cancel();result.completeExceptionally(new CrawlFailure("RESPONSE_TOO_LARGE","OpenAlex响应超过2 MiB，请缩小每页数量",false));return;
                }
                byte[] part=new byte[buffer.remaining()];buffer.get(part);bytes.writeBytes(part);
            }
            subscription.request(1);
        }
        public void onError(Throwable error) {result.completeExceptionally(error);}
        public void onComplete() {result.complete(bytes.toByteArray());}
    }
}
