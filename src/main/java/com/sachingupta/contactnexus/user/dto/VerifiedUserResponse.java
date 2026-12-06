package com.sachingupta.contactnexus.user.dto;

/** Who an access token belongs to; the body of GET /api/v1/auth/verify. */
public record VerifiedUserResponse(Long userId, String email, String name) {
}
