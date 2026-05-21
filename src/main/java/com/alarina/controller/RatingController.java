package com.alarina.controller;

import com.alarina.controller.dto.RatingCreate;
import com.alarina.controller.dto.RatingView;
import com.alarina.controller.dto.UserRatingsResponse;
import com.alarina.model.entity.Rating;
import com.alarina.security.UserPrincipal;
import com.alarina.service.RatingService;
import com.alarina.service.UserPrivacyService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ratings")
public class RatingController {

    private final RatingService ratingService;
    private final UserPrivacyService userPrivacyService;

    public RatingController(RatingService ratingService,
                            UserPrivacyService userPrivacyService) {
        this.ratingService = ratingService;
        this.userPrivacyService = userPrivacyService;
    }

    /** Buyer or seller leaves a rating on a concluded transaction. */
    @PostMapping
    public ResponseEntity<RatingView> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody RatingCreate request) {
        Rating r = ratingService.createRating(
                request.transactionId(),
                principal.getUser(),
                request.score(),
                request.comment());
        return ResponseEntity.status(HttpStatus.CREATED).body(toView(r));
    }

    /** Anyone authenticated can fetch a single rating (reviews are public). */
    @GetMapping("/{id}")
    public ResponseEntity<RatingView> getOne(@PathVariable Long id) {
        Rating r = ratingService.fetchById(id);
        return ResponseEntity.ok(toView(r));
    }

    /** Reputation summary for a user — all reviews written about them. */
    @GetMapping("/user/{userId}")
    public ResponseEntity<UserRatingsResponse> getForUser(@PathVariable Long userId) {
        RatingService.UserRatingsResult result =
                ratingService.getRatingsForUser(userId);
        List<RatingView> views = result.ratings().stream()
                .map(this::toView)
                .toList();
        UserRatingsResponse resp = new UserRatingsResponse(
                result.user().getId(),
                userPrivacyService.redactFullName(result.user().getFullName()),
                views.size(),
                result.averageScore(),
                views
        );
        return ResponseEntity.ok(resp);
    }

    private RatingView toView(Rating r) {
        return new RatingView(
                r.getId(),
                r.getTransaction().getId(),
                r.getTransaction().getItemTitle(),
                r.getRater().getId(),
                userPrivacyService.redactFullName(r.getRater().getFullName()),
                r.getRatee().getId(),
                userPrivacyService.redactFullName(r.getRatee().getFullName()),
                r.getDirection().name(),
                r.getScore(),
                r.getComment(),
                r.getCreatedAt()
        );
    }
}