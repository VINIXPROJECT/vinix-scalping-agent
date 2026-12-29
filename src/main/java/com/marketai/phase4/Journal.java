package com.marketai.phase4;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
@Service public class Journal {
 private final JdbcTemplate db; private final ObjectMapper json;
 public Journal(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;db.execute("create table if not exists agent_state (id varchar(100) primary key, payload text not null)");db.execute("create table if not exists agent_events (id varchar(36) primary key, kind varchar(40), created varchar(40), payload text)");}
 public void save(String id,Object value){try{String p=json.writeValueAsString(value);if(db.update("update agent_state set payload=? where id=?",p,id)==0)db.update("insert into agent_state(id,payload) values (?,?)",id,p);}catch(Exception e){throw new IllegalStateException("Persistence failed",e);}}
 public <T> Optional<T> load(String id,Class<T> type){return db.query("select payload from agent_state where id=?",(r,n)->{try{return json.readValue(r.getString(1),type);}catch(Exception e){throw new IllegalStateException(e);}},id).stream().findFirst();}
 public void delete(String id){db.update("delete from agent_state where id=?",id);}
 public void event(String kind,Object value){try{db.update("insert into agent_events values (?,?,?,?)",UUID.randomUUID().toString(),kind,java.time.Instant.now().toString(),json.writeValueAsString(value));}catch(Exception e){throw new IllegalStateException("Audit failed",e);}}
}
