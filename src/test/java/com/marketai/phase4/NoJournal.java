package com.marketai.phase4;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;

/** For tests: a journal without a database. It keeps nothing and finds nothing. */
public class NoJournal extends Journal {
    private static final class NoDatabase extends JdbcTemplate { @Override public void execute(String sql) { } }

    public NoJournal() { super(new NoDatabase(), null); }
    @Override public void save(String id, Object value) { }
    @Override public <T> Optional<T> load(String id, Class<T> type) { return Optional.empty(); }
    @Override public void delete(String id) { }
    @Override public void event(String kind, Object value) { }
}
