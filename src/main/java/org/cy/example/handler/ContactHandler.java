package org.cy.example.handler;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.amazonaws.services.lambda.runtime.logging.LogLevel;
import com.google.gson.Gson;
import org.apache.commons.validator.routines.EmailValidator;
import org.cy.example.model.Contact;

import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;

import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import software.amazon.awssdk.services.ses.SesClient;
import software.amazon.awssdk.services.ses.model.*;
import software.amazon.awssdk.utils.StringUtils;

import java.util.*;
import java.util.stream.StreamSupport;


public class ContactHandler implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {

    private static final DynamoDbClient dynamoDbClient = DynamoDbClient.builder()
            .region(Region.US_EAST_1).build();
    private static final SesClient sesClient = SesClient.builder()
            .region(Region.US_EAST_1).build();

    //Verified email identities in SES
    private static final String SENDER = "sender@exampl.com";
    private static final String RECEIVER = "receiver@example.com";
    private static final String SUBJECT = "Serverless Contact App";
    private static final String TABLE_NAME = "contacts";

    @Override
    public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent request, Context context) {
        LambdaLogger logger = context.getLogger();
        String method = request.getHttpMethod();

        Gson gson = new Gson();
        Map<String, Object> response = new HashMap<>();

        String body = request.getBody();
        Map contactInfo = gson.fromJson(body, Map.class);

        switch (method) {
            case "POST":
                if (contactInfo.get("email") != null && contactInfo.get("phoneNumber") != null) {
                    logger.log("Executing for POST to add new contact " + contactInfo.get("email"), LogLevel.INFO);
                    saveContactInfo(contactInfo, logger, response);
                }
                break;
            case "GET":
                logger.log("Executing GET to fetch contact info ", LogLevel.INFO);
                if (request.getPathParameters() != null && !request.getPathParameters().isEmpty()) {
                    getContactInfo(request, logger, response);
                } else {
                    getAllContacts(logger, response);
                }
                break;
            case "PUT":
                logger.log("Executing PUT to update contact identified by email " + contactInfo.get("email"), LogLevel.INFO);
                updateContactInfo(contactInfo, logger, response);
                break;
            case "DELETE":
                logger.log("Executing DELETE to delete contact Info", LogLevel.INFO);
                deleteContactInfo(request, logger, response);
                break;
            default:
                response.put("Error", "Invalid method selected");
        }

        Map<String, String> responseHeader = new HashMap<>();
        responseHeader.put("Content-Type", "application/json");

        APIGatewayProxyResponseEvent responseEvent = new APIGatewayProxyResponseEvent();
        responseEvent.withBody(gson.toJson(response, Map.class)).withHeaders(responseHeader);

        if (response.containsKey("Success")) {
            responseEvent.withStatusCode(200);
        } else if (response.containsKey("ValidationError") || response.containsKey("UserError")){
            responseEvent.withStatusCode(400);
        } else {
            responseEvent.withStatusCode(500);
        }
        return responseEvent;
    }

    private void getAllContacts(LambdaLogger logger, Map<String, Object> response) {
        logger.log("Fetching all contacts");
        DynamoDbEnhancedClient enhancedClient = DynamoDbEnhancedClient.builder()
                .dynamoDbClient(dynamoDbClient)
                .build();
        DynamoDbTable<Contact> contactsTable = enhancedClient.table(TABLE_NAME, TableSchema.fromBean(Contact.class));
        Iterable<Contact> result = contactsTable.scan().items();
        boolean isEmpty = StreamSupport.stream(
                Spliterators.spliteratorUnknownSize(result.iterator(), 0), false)
                .noneMatch(e -> true);
        if (!isEmpty) {
            List<Contact> contacts = new ArrayList<>();
            for (Contact contact : result) {
                contacts.add(contact);
            }
            response.put("Contacts", contacts);
        }
    }

    private void deleteContactInfo(APIGatewayProxyRequestEvent request, LambdaLogger logger, Map<String, Object> response) {
        Map<String, String> requestPathParameters = request.getPathParameters();

        if (!StringUtils.isEmpty(requestPathParameters.get("id")) && !StringUtils.isEmpty(requestPathParameters.get("phoneNumber"))) {

            String id = requestPathParameters.get("id");
            String phoneNumber = requestPathParameters.get("phoneNumber");

            Map<String, AttributeValue> returnedItem = dynamoDbClient.getItem(buildItemRequest(id, phoneNumber)).item();
            if (!returnedItem.isEmpty()) {
                logger.log("Delete contact details with the keys; Id: " + id + " PhoneNumber: " + phoneNumber);

                Map<String, AttributeValue> primaryKey = new HashMap<>();
                primaryKey.put("id", AttributeValue.builder().s(id).build());
                primaryKey.put("phoneNumber", AttributeValue.builder().s(phoneNumber).build());

                DeleteItemRequest delItemRequest = DeleteItemRequest.builder()
                        .tableName(TABLE_NAME).key(primaryKey).build();

                try {
                    DeleteItemResponse delResponse = dynamoDbClient.deleteItem(delItemRequest);
                    response.put("message", "Item deleted successfully");
                    sendEmail(logger, "Contact identified by " + id + " and " + phoneNumber + " deleted successfully", " Delete Contact");
                    logger.log("Contact info identified by id: " + id + " deleted successfully");
                    logger.log(delResponse.toString());
                } catch (Exception e) {
                    logger.log("Error occurred deleting Contact info identified by id: " + id);
                    logger.log("Error message " + e.getMessage());
                }
            } else {
                response.put("message", "Malformed url/No contact found with the specified details");
            }
        } else {
            response.put("message", "Malformed url/No contact found with the specified details");
        }
    }

    private void updateContactInfo(Map contactInfo, LambdaLogger logger, Map<String, Object> responseMap) {
        if (validateContact(contactInfo, responseMap)) {
            Map<String, AttributeValue> returnedItem = dynamoDbClient
                    .getItem(buildItemRequest(contactInfo.get("email").toString(), contactInfo.get("phoneNumber").toString()))
                    .item();
            if (!returnedItem.isEmpty()) {
                Map<String, AttributeValue> fromDB = new HashMap<>(returnedItem); //returnedItem is unmodifiable map
                logger.log("Updating contact details with the keys; email: " + contactInfo.get("email") + " PhoneNumber: " + contactInfo.get("phoneNumber"));

                for (Object key : contactInfo.keySet()) {
                    fromDB.put(String.valueOf(key), AttributeValue.builder().s(String.valueOf(contactInfo.get(key))).build());
                }

                PutItemRequest request = PutItemRequest.builder()
                        .tableName(TABLE_NAME).item(fromDB).build();
                updateDynamoDbTable(request, contactInfo, logger, responseMap);
                sendEmail(logger, "Contact identified by " + contactInfo.get("email") + " and " + contactInfo.get("phoneNumber") + " updated successfully", " Update Contact");
            } else {
                responseMap.put("UserError", "No contact with the specified details exists");
            }
        }
    }

    private void getContactInfo(APIGatewayProxyRequestEvent request, LambdaLogger logger, Map<String, Object> response) {
        Map<String, String> requestPathParameters = request.getPathParameters();

        if (!StringUtils.isEmpty(requestPathParameters.get("email")) && !StringUtils.isEmpty(requestPathParameters.get("phoneNumber"))) {
            String id = requestPathParameters.get("email");
            String phoneNumber = requestPathParameters.get("phoneNumber");

            try {
                Map<String, AttributeValue> returnedItem = dynamoDbClient.getItem(buildItemRequest(id, phoneNumber)).item();
                if (returnedItem.isEmpty()) {
                    logger.log("No contact found with the keys; Id: " + id + " PhoneNumber: " + phoneNumber);
                    response.put("UserError", "No contact found with the keys Id " + id + " PhoneNumber: " + phoneNumber);
                } else {
                    for (Map.Entry<String, AttributeValue> entry: returnedItem.entrySet()) {
                        response.put(entry.getKey(), entry.getValue().s());
                    }
                }
            } catch (DynamoDbException e) {
                logger.log("Error fetching item by composite keys: Id " + id + " PhoneNumber: " + phoneNumber, LogLevel.ERROR);
                logger.log("Error " + e.getMessage());
                response.put("Error", "Problem fetching contact info. Please contact Admin with request details");
            }
        } else {
            response.put("UserError", "Malformed request url");
        }
    }

    private void saveContactInfo(Map contactInfo, LambdaLogger logger, Map<String, Object> responseMap) {
        if (validateContact(contactInfo, responseMap)) {
            Map<String, AttributeValue> attributeMap = new HashMap<>();

            for(Object key : contactInfo.keySet()) {
                attributeMap.put(String.valueOf(key), AttributeValue.builder().s(String.valueOf(contactInfo.get(key))).build());
            }

            PutItemRequest request = PutItemRequest.builder()
                    .tableName(TABLE_NAME).item(attributeMap).build();
            updateDynamoDbTable(request, contactInfo, logger, responseMap);
            sendEmail(logger, "Contact identified by " + contactInfo.get("email")+ " and " + contactInfo.get("phoneNumber") + " created successfully", " Create Contact");
        }
    }

    private void updateDynamoDbTable(PutItemRequest request, Map contactInfo, LambdaLogger logger, Map<String, Object> responseMap) {
        try {
            PutItemResponse response = dynamoDbClient.putItem(request);
            logger.log(TABLE_NAME + " was successfully updated. The request id is "
                    + response.responseMetadata().requestId(), LogLevel.INFO);
            responseMap.put("Success", TABLE_NAME + " was successfully updated with contact identified by Id: " + contactInfo.get("email"));
        } catch(ConditionalCheckFailedException ce) {
            logger.log("Error occurred " + ce.getMessage(), LogLevel.ERROR);
            responseMap.put("Error", "Error occurred " + ce.getMessage());
        } catch (ResourceNotFoundException e) {
            logger.log("Error occurred " + e.getMessage(), LogLevel.ERROR);
            System.err.format("Error: The Amazon DynamoDB table \"%s\" can't be found.\n", TABLE_NAME);
            System.err.println("Be sure that it exists and that you've typed its name correctly!");
            responseMap.put("Error", "Error occurred " + e.getMessage());
        } catch (DynamoDbException e) {
            System.err.println(e.getMessage());
            logger.log("Error occurred " + e.getMessage(), LogLevel.ERROR);
            responseMap.put("Error", "Error occurred " + e.getMessage());
        }
    }

    private GetItemRequest buildItemRequest(String id, String phoneNumber) {
        Map<String, AttributeValue> attributeMap = new HashMap<>();
        attributeMap.put("id", AttributeValue.builder().s(id).build());
        attributeMap.put("phoneNumber", AttributeValue.builder().s(phoneNumber).build());

        return GetItemRequest.builder()
                .tableName(TABLE_NAME).key(attributeMap).build();
    }

    private boolean validateContact(Map contact, Map<String, Object> response) {
        boolean isValid = true;
        String regex = "\\d{3}-\\d{3}-\\d{4}";
        if (StringUtils.isEmpty(contact.get("email").toString())
                || !EmailValidator.getInstance().isValid(contact.get("email").toString())
                || !EmailValidator.getInstance(true).isValid(contact.get("email").toString()))  {
            response.put("ValidationError", "Email address is invalid");
            isValid = false;
        } else if (StringUtils.isEmpty(contact.get("phoneNumber").toString())
                || !contact.get("phoneNumber").toString().matches(regex)) {
            response.put("ValidationError", "Phone number is invalid");
            isValid = false;
        }
        return isValid;
    }

    private void sendEmail(LambdaLogger logger, String messageContent, String appendSubject) {
        Destination destination = Destination.builder().toAddresses(RECEIVER).build();
        Content emailBody = Content.builder().data(messageContent).charset("UTF-8").build();
        Body body = Body.builder().text(emailBody).build();
        Message message = Message.builder()
                .subject(Content.builder().data(SUBJECT + appendSubject).charset("UTF-8").build())
                .body(body).build();
        SendEmailRequest request = SendEmailRequest.builder()
                .destination(destination)
                .message(message)
                .source(SENDER).build();

        sesClient.sendEmail(request);
        logger.log("Email sent successfully for " + appendSubject);
    }
}
