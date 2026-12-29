package ru.yurch.engflow.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@ControllerAdvice
public class CatalogUploadAdvice {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public String tooLarge(MaxUploadSizeExceededException exception, HttpServletRequest request, RedirectAttributes redirect) {
        if (request.getRequestURI().equals(request.getContextPath() + "/letters/preview")) {
            redirect.addFlashAttribute("errorMessage", "Файл слишком большой. Лимит: 10 МиБ на файл, суммарно до 16 МиБ.");
            return "redirect:/letters";
        }
        if (!request.getRequestURI().equals(request.getContextPath() + "/catalog-items/import")) {
            throw exception;
        }
        redirect.addFlashAttribute("errorMessage", "Файлы превышают допустимый размер: до 10 МБ каждый, суммарно до 30 МБ");
        return "redirect:/catalog-items/import";
    }
}
