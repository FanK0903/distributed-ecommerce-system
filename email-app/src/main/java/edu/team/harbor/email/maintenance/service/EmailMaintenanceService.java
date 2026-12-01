package edu.team.harbor.email.maintenance.service;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import java.util.UUID;
@Service
public class EmailMaintenanceService {
    private final EmailMaintenanceTransactions transactions;
    public EmailMaintenanceService(EmailMaintenanceTransactions transactions){this.transactions=transactions;}
    public UUID execute(EmailMaintenanceTransactions.Request request) {
        try{return transactions.execute(request);}catch(DataIntegrityViolationException conflict){return transactions.execute(request);}
    }
}
