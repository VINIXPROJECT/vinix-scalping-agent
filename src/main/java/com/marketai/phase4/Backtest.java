package com.marketai.phase4;
import com.marketai.autonomy.Momentum;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController @RequestMapping("/api/v1/backtest") public class Backtest {
 public record Request(List<Double> prices,int quantity,double costPerSide,double slippageBps){}
 @PostMapping public Map<String,Object> run(@RequestBody Request r){if(r.prices()==null||r.prices().size()<22||r.prices().size()>100000||r.quantity()<1||!Double.isFinite(r.costPerSide())||r.costPerSide()<0||!Double.isFinite(r.slippageBps())||r.slippageBps()<0||r.slippageBps()>=10000||r.prices().stream().anyMatch(p->p==null||!Double.isFinite(p)||p<=0))throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"Invalid input");double slip=r.slippageBps()/10000,entry=0,pnl=0,peak=0,drawdown=0;int trades=0,wins=0;boolean pending=false;for(int i=0;i<r.prices().size();i++){double p=r.prices().get(i);if(pending){entry=p*(1+slip);pending=false;}if(entry>0&&(p<=entry*.95||p>=entry*1.10||i==r.prices().size()-1)){double net=(p*(1-slip)-entry)*r.quantity()-2*r.costPerSide();pnl+=net;trades++;if(net>0)wins++;entry=0;peak=Math.max(peak,pnl);drawdown=Math.max(drawdown,peak-pnl);}if(entry==0&&i+1<r.prices().size()&&Momentum.evaluate(r.prices().subList(Math.max(0,i-199),i+1)).eligible())pending=true;}return Map.of("netPnl",pnl,"trades",trades,"wins",wins,"realizedDrawdown",drawdown,"assumption","Ordered premium samples; next sample entry; sampled exits; no approval delay or portfolio limits");}
}
