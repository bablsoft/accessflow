package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.core.api.SavedViewList;
import com.bablsoft.accessflow.core.api.SavedViewService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.internal.web.model.CreateSavedViewRequest;
import com.bablsoft.accessflow.security.internal.web.model.SavedViewResponse;
import com.bablsoft.accessflow.security.internal.web.model.UpdateSavedViewRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/me/saved-views")
@Tag(name = "Me Saved Views", description = "The caller's named views of a list")
@RequiredArgsConstructor
class MeSavedViewController {

    private final SavedViewService savedViewService;

    @GetMapping
    @Operation(summary = "List the caller's saved views of one list, ordered by name")
    @ApiResponse(responseCode = "200", description = "The views; empty when there are none")
    @ApiResponse(responseCode = "400", description = "The list is missing or unknown")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    List<SavedViewResponse> list(@RequestParam String list, Authentication authentication) {
        return savedViewService.list(callerId(authentication), SavedViewList.fromKey(list)).stream()
                .map(SavedViewResponse::from)
                .toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Save a view of a list; a new default replaces the previous one")
    @ApiResponse(responseCode = "201", description = "The created view")
    @ApiResponse(responseCode = "400", description = "Missing field, or a refused list, name or state")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    @ApiResponse(responseCode = "404", description = "The account no longer exists")
    @ApiResponse(responseCode = "409", description = "The name is taken, or the list has the maximum number of views")
    SavedViewResponse create(@Valid @RequestBody CreateSavedViewRequest body, Authentication authentication) {
        return SavedViewResponse.from(savedViewService.create(callerId(authentication), body.toCommand()));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Replace the name, the state and the default flag of a view")
    @ApiResponse(responseCode = "200", description = "The stored view")
    @ApiResponse(responseCode = "400", description = "Missing field, or a refused name or state")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    @ApiResponse(responseCode = "404", description = "The caller has no such view")
    @ApiResponse(responseCode = "409", description = "Another view of the list has this name")
    SavedViewResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateSavedViewRequest body,
                             Authentication authentication) {
        return SavedViewResponse.from(savedViewService.update(callerId(authentication), id, body.toCommand()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a view")
    @ApiResponse(responseCode = "204", description = "The view was deleted")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    @ApiResponse(responseCode = "404", description = "The caller has no such view")
    void delete(@PathVariable UUID id, Authentication authentication) {
        savedViewService.delete(callerId(authentication), id);
    }

    private static UUID callerId(Authentication authentication) {
        return ((JwtClaims) authentication.getPrincipal()).userId();
    }
}
