package fr.comptoir.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Adresses gérées par l'interface : les ouvrir directement doit renvoyer l'application. */
@Configuration
class PageRoutes implements WebMvcConfigurer {
  @Override
  public void addViewControllers(ViewControllerRegistry registry) {
    for (var path : new String[] {"/panier", "/connexion", "/inscription", "/commandes", "/commandes/{id}", "/gestion"}) {
      registry.addViewController(path).setViewName("forward:/index.html");
    }
  }
}
