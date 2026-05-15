package com.alarina.model.enums;

/**
 * Identifies which party a transaction_fee row applies to.
 *
 * <p>Alarina's fee model is a 2% total platform fee, split 50/50: the
 * buyer pays 1% and the seller pays 1%. Each transaction therefore
 * generates two transaction_fee rows — one BUYER, one SELLER — so each
 * side's share is independently recorded and auditable.
 */
public enum FeePayer {
    BUYER,
    SELLER
}