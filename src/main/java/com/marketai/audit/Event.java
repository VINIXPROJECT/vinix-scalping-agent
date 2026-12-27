package com.marketai.audit;

import java.time.LocalDate;

public record Event(LocalDate date, String scope, String type, Status severity, String note) {}
