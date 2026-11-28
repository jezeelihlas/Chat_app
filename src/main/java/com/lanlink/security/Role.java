package com.lanlink.security;

/** Authorisation level carried by a session token. Only ADMIN may send LAN announcements. */
public enum Role {
    USER,
    ADMIN
}
