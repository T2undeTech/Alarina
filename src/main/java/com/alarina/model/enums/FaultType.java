package com.alarina.model.enums;

/**
 * Attribution of fault for a refund-favouring dispute resolution.
 *
 * <p>Drives conditional fee retention in DisputeService.resolve when
 * the outcome is FAVOUR_BUYER:
 * <ul>
 *   <li><b>SELLER_FAULT</b> — buyer gets full refund (their fee returned too).</li>
 *   <li><b>BUYER_FAULT</b> — platform retains the full fee; buyer refund excludes their fee portion.</li>
 *   <li><b>SHARED</b> — platform retains seller's fee only; buyer's fee is refunded.</li>
 * </ul>
 */
public enum FaultType {
    SELLER_FAULT,
    BUYER_FAULT,
    SHARED
}