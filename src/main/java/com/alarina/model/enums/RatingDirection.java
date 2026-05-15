package com.alarina.model.enums;

/**
 * Who is rating whom in a bilateral transaction review.
 *
 * <p>BUYER_TO_SELLER — the buyer is reviewing the seller.
 * <p>SELLER_TO_BUYER — the seller is reviewing the buyer.
 *
 * <p>A completed transaction can have up to two Rating rows — one in
 * each direction.
 */
public enum RatingDirection {
    BUYER_TO_SELLER,
    SELLER_TO_BUYER
}