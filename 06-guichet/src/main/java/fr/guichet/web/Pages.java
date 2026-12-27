package fr.guichet.web;

import fr.guichet.NotFound;
import fr.guichet.org.Agent;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Ce que toutes les pages partagent. */
@ControllerAdvice
class Pages {
  @ModelAttribute("me")
  Agent me(@AuthenticationPrincipal Agent agent) {
    return agent;
  }

  @ExceptionHandler({NotFound.class, MethodArgumentTypeMismatchException.class})
  @ResponseStatus(HttpStatus.NOT_FOUND)
  String notFound(Model model) {
    model.addAttribute("status", 404);
    return "error";
  }

  /** Premier message d'erreur d'un formulaire, ou null s'il est valide. */
  static String firstError(BindingResult result) {
    return result.hasErrors() ? Objects.requireNonNullElse(result.getAllErrors().getFirst().getDefaultMessage(), "Formulaire invalide.") : null;
  }
}
