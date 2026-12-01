package edu.team.harbor.store.errors;

import edu.team.harbor.store.catalog.controller.CatalogPageController;
import edu.team.harbor.store.order.controller.OrderPageController;
import edu.team.harbor.store.admin.controller.DiagnosticsPageController;
import jakarta.validation.ConstraintViolationException;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.ModelAndView;

@Order(0)
@ControllerAdvice(assignableTypes={CatalogPageController.class,OrderPageController.class,DiagnosticsPageController.class})
public class PageExceptionAdvice {
    @ExceptionHandler(StoreException.class)
    public ModelAndView store(StoreException error) {return page(error.getStatus().value());}
    @ExceptionHandler({ConstraintViolationException.class,MethodArgumentTypeMismatchException.class,org.springframework.web.bind.ServletRequestBindingException.class})
    public ModelAndView invalid(Exception error) {return page(400);}
    private ModelAndView page(int status) {
        var view=new ModelAndView("error");view.setStatus(org.springframework.http.HttpStatus.valueOf(status));view.addObject("status",status);return view;
    }
}
