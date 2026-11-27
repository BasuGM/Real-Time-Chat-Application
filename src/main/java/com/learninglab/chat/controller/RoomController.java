package com.learninglab.chat.controller;

import com.learninglab.chat.dto.CreateRoomRequest;
import com.learninglab.chat.dto.MemberResponse;
import com.learninglab.chat.dto.PagedResponse;
import com.learninglab.chat.dto.RoomResponse;
import com.learninglab.chat.service.MembershipService;
import com.learninglab.chat.service.RoomService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/rooms")
public class RoomController {

    private final RoomService roomService;
    private final MembershipService membershipService;

    public RoomController(RoomService roomService, MembershipService membershipService) {
        this.roomService = roomService;
        this.membershipService = membershipService;
    }

    @PostMapping
    public ResponseEntity<RoomResponse> create(@AuthenticationPrincipal Jwt jwt,
                                               @Valid @RequestBody CreateRoomRequest request) {
        RoomResponse room = roomService.create(UUID.fromString(jwt.getSubject()), request);
        return ResponseEntity.created(URI.create("/api/rooms/" + room.id())).body(room);
    }

    @GetMapping
    public PagedResponse<RoomResponse> list(
            @PageableDefault(size = 20, sort = {"createdAt", "id"}, direction = Sort.Direction.DESC) Pageable pageable) {
        return roomService.list(pageable);
    }

    @GetMapping("/{id}")
    public RoomResponse get(@PathVariable UUID id) {
        return roomService.getById(id);
    }

    @PostMapping("/{id}/join")
    public ResponseEntity<Void> join(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        membershipService.join(id, UUID.fromString(jwt.getSubject()));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}/members/me")
    public ResponseEntity<Void> leave(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        membershipService.leave(id, UUID.fromString(jwt.getSubject()));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/members")
    public List<MemberResponse> members(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return membershipService.listMembers(id, UUID.fromString(jwt.getSubject()));
    }
}
