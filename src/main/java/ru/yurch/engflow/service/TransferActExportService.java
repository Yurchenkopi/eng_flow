package ru.yurch.engflow.service;

import org.springframework.stereotype.Service;
import ru.yurch.engflow.model.TransferAct;

@Service
public class TransferActExportService {

    public byte[] docx(TransferAct act) {
        return TransferActDocxRenderer.render(act);
    }

    public byte[] pdf(TransferAct act) {
        return TransferActPdfRenderer.render(act);
    }

}
