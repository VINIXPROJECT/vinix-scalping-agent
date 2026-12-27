package com.marketai.ai;
import org.springframework.stereotype.Service;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import java.util.function.Consumer;
@Service
public class AnalysisQueue {
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(2),new ThreadPoolExecutor.AbortPolicy());
    private final AiResearchService ai;
    public AnalysisQueue(AiResearchService ai){this.ai=ai;}
    public boolean submit(String input, Consumer<String> result){
        try { worker.execute(()->{try {result.accept(ai.explain(input));} catch(RuntimeException e){result.accept("AI analysis failed; use Java rationale.");}}); return true; }
        catch(RejectedExecutionException e){return false;}
    }
    @PreDestroy public void shutdown(){worker.shutdownNow();}
}
