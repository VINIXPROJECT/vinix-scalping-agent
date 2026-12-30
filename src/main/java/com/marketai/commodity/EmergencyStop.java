package com.marketai.commodity;

/** Read-only: is the dashboard's emergency stop on? The commodity desk only asks; it has no way to place or cancel an order. */
public interface EmergencyStop { boolean active(); }
