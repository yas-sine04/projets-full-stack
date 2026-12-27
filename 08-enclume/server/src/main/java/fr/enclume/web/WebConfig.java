package fr.enclume.web;

import fr.enclume.Settings;
import fr.enclume.account.Viewer;
import fr.enclume.git.GitStore;
import java.io.IOException;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

@Configuration
class WebConfig implements WebMvcConfigurer {
  @Bean
  GitStore gitStore(Settings settings) {
    return new GitStore(settings.dataDir().resolve("repos"));
  }

  @Override
  public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    resolvers.add(new HandlerMethodArgumentResolver() {
      @Override
      public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType() == Viewer.class;
      }

      @Override
      public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer container, NativeWebRequest request, WebDataBinderFactory binders) {
        return request.getAttribute(ApiFilter.VIEWER, RequestAttributes.SCOPE_REQUEST);
      }
    });
  }

  /** Les fichiers compilés portent leur empreinte dans leur nom ; toute autre adresse affiche l'application. */
  @Override
  public void addResourceHandlers(ResourceHandlerRegistry registry) {
    registry.addResourceHandler("/assets/**").addResourceLocations("classpath:/public/assets/").setCacheControl(CacheControl.maxAge(java.time.Duration.ofDays(365)).cachePublic().immutable());
    registry.addResourceHandler("/**").addResourceLocations("classpath:/public/").setCacheControl(CacheControl.noCache()).resourceChain(false).addResolver(new PathResourceResolver() {
      @Override
      protected Resource getResource(String path, Resource location) throws IOException {
        if (path.startsWith("api/") || path.startsWith("git/")) return null;
        var found = path.isEmpty() ? null : super.getResource(path, location);
        var index = new ClassPathResource("/public/index.html");
        return found != null ? found : index.exists() ? index : null;
      }
    });
  }

  @Override
  public void addViewControllers(org.springframework.web.servlet.config.annotation.ViewControllerRegistry registry) {
    registry.addViewController("/").setViewName("forward:/index.html");
  }
}
